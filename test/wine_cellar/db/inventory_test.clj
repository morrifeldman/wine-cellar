(ns wine-cellar.db.inventory-test
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [honey.sql :as sql]
            [next.jdbc :as jdbc]
            [wine-cellar.db.api :as db]
            [wine-cellar.db.connection :refer [ds q-one]]
            [wine-cellar.db.migrations :as migrations]
            [wine-cellar.test-support :as ts]))

(use-fixtures :once ts/with-system)

(defn- new-wine!
  [quantity]
  (:id (db/create-wine {:producer "ZZ Test Producer"
                        :country "France"
                        :region "Bordeaux"
                        :style "Red"
                        :quantity quantity
                        :original_quantity quantity})))

(deftest restock-raises-original-quantity
  (let [id (new-wine! 2)]
    (db/adjust-quantity id 3 {:reason "restock"})
    (let [wine (db/get-wine id false)]
      (is (= 5 (:quantity wine)))
      (is (= 5 (:original_quantity wine))))
    (testing "the history row records the new original quantity"
      (is (= 5 (:original_quantity (first (db/get-inventory-history id))))))))

(deftest drinking-leaves-original-quantity-alone
  (let [id (new-wine! 4)]
    (db/adjust-quantity id -1 {:reason "drunk"})
    (let [wine (db/get-wine id false)]
      (is (= 3 (:quantity wine)))
      (is (= 4 (:original_quantity wine))))))

(defn- wine [id] (db/get-wine id false))

(deftest adjusting-returns-the-wine-and-refuses-negative-stock
  (let [id (new-wine! 1)]
    (is (= 0 (:quantity (db/adjust-quantity id -1 {:reason "drunk"}))))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo
                          #"negative"
                          (db/adjust-quantity id -1 {:reason "drunk"})))
    (is (= 0 (:quantity (wine id))))
    (is (= 1 (count (db/get-inventory-history id))))))

(deftest coravin-pours-open-and-finish-a-bottle
  (let [id (new-wine! 2)]
    (testing "the first pour opens a bottle without using one up"
      (let [w (db/coravin-pour id 5 {:notes "ZZ first"})]
        (is (= 2 (:quantity w)))
        (is (some? (:open_bottle_opened_at w)))
        (is (= 5.0 (double (:open_bottle_oz_poured w))))))
    (testing "pours add up until the bottle (25.4 oz) is empty"
      (db/coravin-pour id 10)
      (let [w (db/coravin-pour id 11)]
        (is (= 1 (:quantity w)))
        (is (nil? (:open_bottle_opened_at w)))
        (is (= ["drunk" "coravin_pour" "coravin_pour" "coravin_pour"]
               (map :reason (db/get-inventory-history id))))))
    (testing "finishing an open bottle by hand"
      (db/coravin-pour id 3)
      (let [w (db/finish-open-bottle id {})]
        (is (= 0 (:quantity w)))
        (is (nil? (:open_bottle_opened_at w))))
      (is (nil? (db/finish-open-bottle id {})) "nothing open any more"))
    (testing "no pouring from an empty cellar"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo
                            #"No bottles"
                            (db/coravin-pour id 2))))))

(deftest coravin-drinking-can-be-backdated
  (let [id (new-wine! 2)
        day #(subs (str %) 0 10)
        history #(map (juxt :reason (comp day :occurred_at))
                      (db/get-inventory-history id))]
    (testing "the first pour dates the opening too"
      (is (= "2026-01-05"
             (day (:open_bottle_opened_at
                   (db/coravin-pour id 5 {:occurred_at "2026-01-05"}))))))
    (testing "a later pour leaves the opening alone"
      (is (= "2026-01-05"
             (day (:open_bottle_opened_at
                   (db/coravin-pour id 5 {:occurred_at "2026-01-06"}))))))
    (db/finish-open-bottle id {:occurred_at "2026-01-07"})
    (is (= [["drunk" "2026-01-07"] ["coravin_pour" "2026-01-06"]
            ["coravin_pour" "2026-01-05"]]
           (history)))
    (testing "the pour that empties a bottle dates its finish"
      (db/coravin-pour id 26 {:occurred_at "2026-01-08"})
      (is (= ["drunk" "2026-01-08"] (first (history)))))))

(deftest history-records-can-be-corrected-and-deleted
  (let [id (new-wine! 3)
        _ (db/adjust-quantity id -1 {:reason "drunk"})
        row (first (db/get-inventory-history id))]
    (testing "changing the amount moves the wine's quantity by the difference"
      (db/update-inventory-history! (:id row) {:change_amount -2})
      (is (= 1 (:quantity (wine id)))))
    (is (true? (db/delete-inventory-history! (:id row))))
    (testing "deleting the drink puts its bottles back"
      (is (= 3 (:quantity (wine id)))))
    (is (false? (db/delete-inventory-history! (:id row))) "already gone")))

(defn- latest-row [id] (first (db/get-inventory-history id)))

(deftest deleting-history-undoes-its-stock-change
  (testing "a restock comes off the stock and the laid-down count"
    (let [id (new-wine! 2)]
      (db/adjust-quantity id 3 {:reason "restock"})
      (db/delete-inventory-history! (:id (latest-row id)))
      (is (= [2 2] ((juxt :quantity :original_quantity) (wine id))))))
  (testing "a restock whose bottles are gone can't be undone"
    (let [id (new-wine! 0)]
      (db/adjust-quantity id 2 {:reason "restock"})
      (let [restock (latest-row id)]
        (db/adjust-quantity id -2 {:reason "drunk"})
        (is (thrown-with-msg? clojure.lang.ExceptionInfo
                              #"Can't undo"
                              (db/delete-inventory-history! (:id restock))))
        (is (= 0 (:quantity (wine id))))
        (is (= 2 (count (db/get-inventory-history id))) "row kept"))))
  (testing "moves out of the cellar and back are undone one bottle at a time"
    (let [id (new-wine! 3)]
      (db/take-out-of-cellar id 2)
      (is (= ["taken_out" "taken_out"]
             (map :reason (db/get-inventory-history id)))
          "a row per bottle")
      (db/delete-inventory-history! (:id (latest-row id)))
      (is (= 1 (:out_quantity (wine id))))
      (db/take-out-of-cellar id -1)
      (db/delete-inventory-history! (:id (latest-row id)))
      (is (= 1 (:out_quantity (wine id))) "the put-back is undone")
      (is (= 3 (:quantity (wine id))) "stock never moved"))))

(deftest bottles-go-out-of-the-cellar-and-back
  (let [id (new-wine! 3)]
    (testing "taking out keeps the bottle in stock"
      (let [w (db/take-out-of-cellar id 2)]
        (is (= 3 (:quantity w)))
        (is (= 2 (:out_quantity w)))))
    (testing "it can go back to the cellar"
      (is (= 1 (:out_quantity (db/take-out-of-cellar id -1)))))
    (testing "drinking takes a bottle already out first"
      (let [w (db/adjust-quantity id -1 {:reason "drunk"})]
        (is (= 2 (:quantity w)))
        (is (= 0 (:out_quantity w)))))
    (testing "moves are logged without changing stock"
      (is (= ["drunk" "put_back" "taken_out" "taken_out"]
             (map :reason (db/get-inventory-history id))))
      (is (every? zero?
                  (map :change_amount (rest (db/get-inventory-history id)))))))
  (testing "can't move more than the cellar holds, or return what isn't there"
    (let [id (new-wine! 1)]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo
                            #"out of the cellar to put back"
                            (db/take-out-of-cellar id -1)))
      (db/take-out-of-cellar id 1)
      (is (thrown-with-msg? clojure.lang.ExceptionInfo
                            #"left in the cellar"
                            (db/take-out-of-cellar id 1))))))

(deftest bottles-out-never-exceed-stock
  (let [id (new-wine! 2)]
    (db/take-out-of-cellar id 2)
    (testing "a gift of the last cellar bottle comes from those taken out"
      (db/adjust-quantity id -1 {:reason "gift"})
      (is (= 1 (:out_quantity (wine id)))))
    (testing "opening the only bottle left counts it as no longer out"
      (let [w (db/coravin-pour id 2)]
        (is (= 1 (:quantity w)))
        (is (= 0 (:out_quantity w)))))))

(deftest last-activity-follows-the-latest-stock-change
  (let [id (new-wine! 2)]
    (testing "a new wine's activity is when it was added"
      (is (= (str (:created_at (wine id)))
             (str (:last_activity_at (wine id))))))
    (testing "a drink dated later moves it to that date"
      (db/adjust-quantity id -1 {:reason "drunk" :occurred_at "2031-05-04"})
      (is (re-find #"2031-05-04" (str (:last_activity_at (wine id))))))
    (testing "the list carries it too"
      (is (some #(and (= id (:id %)) (:last_activity_at %))
                (db/get-wines-for-list))))))

(defn- open-oz
  "Ounces poured from the wine's open bottle, or nil when none is open."
  [w]
  (when (:open_bottle_opened_at w) (double (:open_bottle_oz_poured w))))

(def ^:private stock-now (juxt :quantity :out_quantity open-oz))

(deftest opening-takes-a-bottle-already-out
  (testing "the opened bottle no longer counts as out"
    (let [id (new-wine! 3)]
      (db/take-out-of-cellar id 1)
      (is (= [3 0 5.0] (stock-now (db/coravin-pour id 5))))
      (testing "and later pours leave the other bottles out alone"
        (db/take-out-of-cellar id 1)
        (is (= [3 1 10.0] (stock-now (db/coravin-pour id 5)))))))
  (testing "a bottle opened and emptied in one pour"
    (let [id (new-wine! 3)]
      (db/take-out-of-cellar id 2)
      (is (= [2 1 nil] (stock-now (db/coravin-pour id 26)))))))

(deftest using-the-last-bottle-closes-it
  (doseq [reason ["drunk" "gift" "broken"]]
    (testing reason
      (let [id (new-wine! 1)]
        (db/coravin-pour id 5)
        (is (= [0 0 nil]
               (stock-now (db/adjust-quantity id -1 {:reason reason}))))
        (testing "and undoing it brings the bottle back open"
          (db/delete-inventory-history! (:id (latest-row id)))
          (is (= [1 0 5.0] (stock-now (wine id))))))))
  (testing "drinking the open bottle along with the sealed ones"
    (let [id (new-wine! 3)]
      (db/coravin-pour id 5)
      (is (= [0 0 nil]
             (stock-now (db/adjust-quantity id -3 {:reason "drunk"}))))))
  (testing "correcting a drink to include the open bottle"
    (let [id (new-wine! 2)]
      (db/coravin-pour id 5)
      (db/adjust-quantity id -1 {:reason "drunk"})
      (is (= [1 0 5.0] (stock-now (wine id))))
      (db/update-inventory-history! (:id (latest-row id)) {:change_amount -2})
      (is (= [0 0 nil] (stock-now (wine id))))))
  (testing "a restock can't be undone while its only bottle is open"
    (let [id (new-wine! 0)]
      (db/adjust-quantity id 1 {:reason "restock"})
      (let [restock (latest-row id)]
        (db/coravin-pour id 5)
        (is (thrown-with-msg? clojure.lang.ExceptionInfo
                              #"Can't undo"
                              (db/delete-inventory-history! (:id restock))))
        (is (= [1 0 5.0] (stock-now (wine id))))))))

(deftest drinking-a-sealed-bottle-leaves-the-open-one-alone
  (let [id (new-wine! 3)]
    (db/coravin-pour id 5)
    (is (= [2 0 5.0] (stock-now (db/adjust-quantity id -1 {:reason "drunk"}))))
    (is (not (:finished_open_bottle (latest-row id))))
    (db/coravin-pour id 4)
    (testing "editing a later pour still counts the earlier ones"
      (db/update-inventory-history! (:id (latest-row id)) {:oz 3})
      (is (= [2 0 8.0] (stock-now (wine id)))))
    (testing "finishing it starts the next bottle from nothing"
      (db/finish-open-bottle id {})
      (is (true? (:finished_open_bottle (latest-row id))))
      (db/coravin-pour id 2)
      (db/update-inventory-history! (:id (latest-row id)) {:oz 1})
      (is (= [1 0 1.0] (stock-now (wine id)))))))

(deftest undoing-a-finished-bottle-reopens-it
  (testing "with its pours and the day it was opened"
    (let [id (new-wine! 2)]
      (db/coravin-pour id 26)
      (db/coravin-pour id 5 {:occurred_at "2026-01-05"})
      (db/coravin-pour id 4 {:occurred_at "2026-01-06"})
      (let [before (wine id)]
        (db/finish-open-bottle id {:notes "ZZ my own note"})
        (db/delete-inventory-history! (:id (latest-row id)))
        (is (= [1 0 9.0] (stock-now (wine id))))
        (is (= (:open_bottle_opened_at before)
               (:open_bottle_opened_at (wine id)))))))
  (testing "a later bottle's pours join it when that one is still open"
    (let [id (new-wine! 2)]
      (db/coravin-pour id 5)
      (db/finish-open-bottle id {})
      (let [finish (latest-row id)]
        (db/coravin-pour id 4)
        (db/delete-inventory-history! (:id finish))
        (is (= [2 0 9.0] (stock-now (wine id)))))))
  (testing "nothing reopens when a later bottle was finished too"
    (let [id (new-wine! 2)]
      (db/coravin-pour id 5)
      (db/finish-open-bottle id {})
      (let [finish (latest-row id)]
        (db/coravin-pour id 4)
        (db/finish-open-bottle id {})
        (db/delete-inventory-history! (:id finish))
        (is (= [1 0 nil] (stock-now (wine id))))))))

(deftest old-history-learns-which-drinks-finished-the-open-bottle
  (let [forget! (fn [id]
                  (q-one {:update :inventory_history
                          :set {:finished_open_bottle false}
                          :where [:= :wine_id id]}))
        finished (fn [id]
                   (map :finished_open_bottle (db/get-inventory-history id)))
        finished-id (new-wine! 3)
        still-open-id (new-wine! 3)
        stuck-id (new-wine! 1)]
    (db/coravin-pour finished-id 5)
    (db/finish-open-bottle finished-id {:notes "ZZ my own note"})
    (db/adjust-quantity finished-id -1 {:reason "drunk"})
    (db/coravin-pour still-open-id 5)
    (db/adjust-quantity still-open-id -1 {:reason "drunk"})
    (db/coravin-pour stuck-id 5)
    (db/adjust-quantity stuck-id -1 {:reason "gift"})
    (run! forget! [finished-id still-open-id stuck-id])
    ;; What the bug left behind: none in stock, one open.
    (q-one {:update :wines
            :set {:open_bottle_opened_at [:now] :open_bottle_oz_poured 5}
            :where [:= :id stuck-id]})
    (jdbc/execute!
     ds
     (sql/format
      (:sql (some #(when (= "0022-history-finished-open-bottle" (:id %)) %)
                  migrations/migrations))))
    (is (= [false true false] (finished finished-id)))
    (is (= [false false] (finished still-open-id)) "a sealed bottle was drunk")
    (is (= [2 0 5.0] (stock-now (wine still-open-id))))
    (is (= [true false] (finished stuck-id)))
    (is (= [0 0 nil] (stock-now (wine stuck-id))) "no longer shown open")))

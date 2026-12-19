(ns wine-cellar.scripts.perf-seed
  "Test data for the frontend performance tools in dev/perf: a cellar big
   enough that slow renders show. Every record's name starts with \"ZZ \", so
   clean! can find them again. Load + run in the backend REPL (scripts/ is
   not on its classpath, hence load-file):
     (load-file \"scripts/wine_cellar/scripts/perf_seed.clj\")
     (wine-cellar.scripts.perf-seed/seed!)   ; => id of the wine with notes
     (wine-cellar.scripts.perf-seed/clean!)
   or from a shell: dev/perf/seed.sh, dev/perf/seed.sh clean"
  (:require [next.jdbc :as jdbc]
            [wine-cellar.db.api :as db-api]
            [wine-cellar.db.connection :refer [ds]]))

(def ^:private places
  [["France" "Burgundy"] ["France" "Bordeaux"] ["Italy" "Piedmont"]
   ["Spain" "Rioja"] ["USA" "Napa"]])

(def ^:private styles ["Red" "White" "Sparkling" "Rosé"])

(def ^:private summary
  (apply str (repeat 8 "Lovely dark fruit, firm tannin, long finish. ")))

(def ^:private note-text
  (apply str (repeat 6 "Cherry, earth, bright acid, chalky tannin. ")))

(def ^:private reply
  (apply str
         "**Syrah** or *Rioja*. "
         (repeat
          6
          "Look for savory, peppery reds with firm tannin and bright acid. ")))

(defn- seed-wines!
  "200 wines, \"ZZ Cuvee 0\" to \"ZZ Cuvee 199\", spread over five regions
   (40 each) and four styles; the first gets 15 tasting notes. Returns its id."
  []
  (let [ids (doall (for [i (range 200)]
                     (let [[country region] (nth places (mod i 5))]
                       (:id (db-api/create-wine {:name (str "ZZ Cuvee " i)
                                                 :producer (str "Domaine "
                                                                (mod i 37))
                                                 :country country
                                                 :region region
                                                 :style (nth styles (mod i 4))
                                                 :quantity (inc (mod i 6))
                                                 :vintage (+ 1990 (mod i 33))
                                                 :ai_summary summary})))))]
    (doseq [i (range 15)]
      (jdbc/execute!
       ds
       ["insert into tasting_notes (wine_id, notes, rating, tasting_date)
         values (?, ?, ?, current_date - ?::int)"
        (first ids) note-text (+ 85 (mod i 10)) (* i 30)]))
    (first ids)))

(defn- seed-bar!
  "40 recipes (\"ZZ Sour 0\"...) and 40 spirits (\"ZZ Rye 0\"...)"
  []
  (doseq [i (range 40)]
    (jdbc/execute! ds
                   ["insert into cocktail_recipes (name) values (?)"
                    (str "ZZ Sour " i)])
    (jdbc/execute! ds
                   ["insert into spirits (name, category) values (?, ?)"
                    (str "ZZ Rye " i)
                    (nth ["whiskey" "gin" "rum" "tequila"] (mod i 4))])))

(defn- seed-chat!
  "8 conversations (\"ZZ Talk 0\"...) of 30 markdown messages each, for the
   user the dev auth token is minted for"
  [user-email]
  (doseq [c (range 8)]
    (let [conv (db-api/create-conversation! {:user_email user-email
                                             :title (str "ZZ Talk " c)
                                             :provider "anthropic"})]
      (doseq [m (range 30)]
        (db-api/append-conversation-message!
         {:conversation_id (:id conv)
          :is_user (even? m)
          :content
          (if (even? m) (str "What pairs with lamb, take " m "?") reply)})))))

(defn clean!
  "Delete everything seed! made (and any other ZZ test record)"
  []
  (doseq
    [q
     ["delete from tasting_notes where wine_id in
              (select id from wines where name like 'ZZ %')"
      "delete from wines where name like 'ZZ %'"
      "delete from cocktail_recipes where name like 'ZZ %'"
      "delete from spirits where name like 'ZZ %'"
      "delete from ai_conversations where title like 'ZZ %'"]]
    (jdbc/execute! ds [q]))
  :clean)

(defn seed!
  "Start from a clean slate, seed, and return the id of the wine that has
   tasting notes (dev/perf/seed.sh writes it to dev/perf/.wine-id)"
  ([] (seed! "test@example.com"))
  ([user-email]
   (clean!)
   (let [wine-id (seed-wines!)]
     (seed-bar!)
     (seed-chat! user-email)
     wine-id)))

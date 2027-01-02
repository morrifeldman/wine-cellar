(ns wine-cellar.api.request-specs-test
  "Request bodies are validated against their specs. These specs were once
   referenced without being defined, so only the keys' presence was checked."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [wine-cellar.ai.core]
            [wine-cellar.db.api :as db]
            [wine-cellar.test-support :as ts]))

(use-fixtures :once ts/with-system)

(defn- new-wine!
  []
  (:id (db/create-wine {:producer "ZZ Spec Test"
                        :country "France"
                        :region "Loire"
                        :style "White"
                        :quantity 3})))

(deftest adjust-quantity-body
  (let [url (str "/api/wines/by-id/" (new-wine!) "/adjust-quantity")]
    (testing "a numeric adjustment is accepted"
      (is (= 200 (:status (ts/request :post url {:adjustment -1})))))
    (testing "a non-numeric adjustment is rejected with an explanation"
      (let [{:keys [status body]} (ts/request :post url {:adjustment "two"})]
        (is (= 400 status))
        (is (re-find #"adjustment" (:details body)))))))

(deftest a-gift-has-purchase-notes-and-no-shop
  (let [id (new-wine!)
        url (str "/api/wines/by-id/" id)
        listed (fn []
                 (->> (ts/request :get "/api/wines/list")
                      :body
                      (filter #(= id (:id %)))
                      first))]
    (is (= 200
           (:status (ts/request :put
                                url
                                {:price nil
                                 :purveyor nil
                                 :purchase_date nil
                                 :purchase_notes "Gift from Ana"}))))
    (is (= "Gift from Ana" (:purchase_notes (listed))))
    (testing "notes can be cleared"
      (is (= 200 (:status (ts/request :put url {:purchase_notes nil}))))
      (is (nil? (:purchase_notes (listed)))))))

(deftest conversation-message-body
  (let [{conversation :body}
        (ts/request :post "/api/conversations" {:provider "anthropic"})
        url (str "/api/conversations/" (:id conversation) "/messages")]
    ;; An AI message, so the handler doesn't ask a model for a title.
    (testing "a well-formed message is accepted"
      (is (= 201
             (:status (ts/request :post url {:is_user false :content "Hi"})))))
    (testing "is_user must be a boolean"
      (is (= 400
             (:status (ts/request :post url {:is_user "yes" :content "Hi"})))))
    (testing "content must be a string"
      (is (= 400
             (:status (ts/request :post url {:is_user true :content 7})))))))

(deftest a-failing-title-call-keeps-the-message
  (let [{conversation :body}
        (ts/request :post "/api/conversations" {:provider "anthropic"})]
    (with-redefs [wine-cellar.ai.core/generate-conversation-title
                  (fn [_ _]
                    (throw (ex-info "Anthropic is down" {:status 401})))]
      (let [{:keys [status body]}
            (ts/request
             :post
             (str "/api/conversations/" (:id conversation) "/messages")
             {:is_user true :content "Which red tonight?"})]
        (is (= 201 status))
        (is (= "Which red tonight?" (get-in body [:message :content])))))))

(deftest context-note-keeps-the-list-state
  (let [{conversation :body}
        (ts/request :post "/api/conversations" {:provider "anthropic"})
        url (str "/api/conversations/" (:id conversation) "/messages")
        wine-id (new-wine!)
        note-back (fn [list-state]
                    (get-in (ts/request :post
                                        url
                                        {:is_user false
                                         :content "Hi"
                                         :context_note {:label "1 wine"
                                                        :wine_ids [wine-id]
                                                        :list_state
                                                        list-state}})
                            [:body :message :context_note]))]
    (testing "the list's settings come back as they were sent"
      (let [note (note-back "{:filters {:styles [\"Red\"]}}")]
        (is (= "{:filters {:styles [\"Red\"]}}" (:list_state note)))
        (is (= [wine-id] (:wine_ids note)))))
    (testing "anything but a string is dropped"
      (is (not (contains? (note-back {:filters "x"}) :list_state))))))

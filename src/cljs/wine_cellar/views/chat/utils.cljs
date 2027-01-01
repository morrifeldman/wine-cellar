(ns wine-cellar.views.chat.utils
  (:require [clojure.string :as string]
            [reagent.core :as r]
            [wine-cellar.views.components.image-upload :as image-upload]))

(defn escape-regex
  [s]
  (when s (string/replace s (re-pattern "[-/\\\\^$*+?.()|[\\\\]{}]") "\\\\$&")))

(defn calculate-matches
  "Find all occurrences of term in messages. Returns vector of {:message-id :match-idx}."
  [messages term]
  (if (or (empty? messages) (string/blank? term))
    []
    (let [escaped (escape-regex term)
          regex (js/RegExp. escaped "gi")]
      (->> messages
           (mapcat (fn [msg]
                     (let [text (or (:text msg) "")
                           msg-id (:id msg)
                           matches (vec (.matchAll text regex))]
                       (map-indexed (fn [idx _]
                                      {:message-id msg-id :match-idx idx})
                                    matches))))
           vec))))

(def ^:private matches-cache (atom nil))

(defn search-matches
  "The open conversation's matches for the in-chat search term. Derived on
  read rather than stored, and cached on the messages and term."
  [chat-state]
  (let [msgs (:messages chat-state)
        term (:local-search-term chat-state)
        cached @matches-cache]
    (if (and cached (identical? msgs (:msgs cached)) (= term (:term cached)))
      (:matches cached)
      (let [matches (calculate-matches msgs term)]
        (reset! matches-cache {:msgs msgs :term term :matches matches})
        matches))))

(defn mobile?
  []
  (boolean (and (exists? js/navigator)
                (pos? (or (.-maxTouchPoints js/navigator) 0)))))

(defn handle-clipboard-image
  "Process an image file/blob from clipboard and set it as attached image"
  [file-or-blob attached-image]
  (image-upload/file->jpeg-data-url file-or-blob #(reset! attached-image %)))

(defn handle-paste-event
  "Handle paste events to detect and process clipboard images"
  [event attached-image]
  (when-let [items (.-items (.-clipboardData event))]
    (dotimes [i (.-length items)]
      (let [item (aget items i)]
        (when (and (.-type item) (.startsWith (.-type item) "image/"))
          (when-let [file (.getAsFile item)]
            (handle-clipboard-image file attached-image)))))))

(defn combine-wine-lists
  "Merge two wine collections, keeping the order of the first and
   removing duplicates by id."
  [primary secondary]
  (let [initial-seen (into #{} (keep :id primary))]
    (first (reduce (fn [[wines seen] wine]
                     (let [wine-id (:id wine)]
                       (if (and wine-id (contains? seen wine-id))
                         [wines seen]
                         [(conj wines wine)
                          (if wine-id (conj seen wine-id) seen)])))
                   [(vec primary) initial-seen]
                   secondary))))

(defn api-message->ui
  [message]
  (when message
    {:id (:id message)
     :text (:content message)
     :is-user (:is_user message)
     :context-note (:context_note message)
     :timestamp (some-> (:created_at message)
                        js/Date.parse
                        js/Date.)}))

(defn unanswered-question?
  "True when the conversation ends on the user's message, as it does after
   forking at a question or cancelling a request."
  [state]
  (boolean (:is-user (last (get-in state [:chat :messages])))))

(defn find-message-index
  [messages message-id]
  (->> messages
       (keep-indexed (fn [idx message] (when (= (:id message) message-id) idx)))
       first))

;; The chat's filter bar sits above the messages, which open scrolled to the
;; bottom, so it is usually out of sight.
(def filters-id "chat-filters")

(defn reveal-filters!
  "Slide the chat's filter bar into view, once it has rendered. Sliding in, it
   mounts a frame or two after the render that asks for it, so look for a few
   frames."
  []
  (letfn [(reveal [frames-left]
            (if-let [el (.getElementById js/document filters-id)]
              (.scrollIntoView el #js {:behavior "smooth" :block "start"})
              (when (pos? frames-left)
                (js/requestAnimationFrame #(reveal (dec frames-left))))))]
    (r/after-render #(reveal 10))))

;; Scroll intent management
;; Intent types: :bottom, :search-match, :position, nil

(defn set-scroll-intent!
  "Set a scroll intent in app-state. Intent is a map like:
   {:type :bottom}
   {:type :search-match}
   {:type :position :top 123}"
  [app-state intent]
  (swap! app-state assoc-in [:chat :scroll-intent] intent))

(defn clear-scroll-intent!
  [app-state]
  (swap! app-state assoc-in [:chat :scroll-intent] nil))

(defn scroll-to-bottom!
  ([container] (scroll-to-bottom! container "auto"))
  ([container behavior]
   (when container
     (.scrollTo container
                #js {:top (.-scrollHeight container) :behavior behavior}))))

(defn away-from-bottom?
  "True when the container is scrolled more than a line or two off its end."
  [container]
  (> (- (.-scrollHeight container)
        (.-scrollTop container)
        (.-clientHeight container))
     60))

(defn scroll-to-element!
  [element-id container]
  (when-let [el (.getElementById js/document element-id)]
    (when container
      (let [el-rect (.getBoundingClientRect el)
            container-rect (.getBoundingClientRect container)
            relative-top (- (.-top el-rect) (.-top container-rect))
            current-scroll (.-scrollTop container)
            center-offset (- (/ (.-height container-rect) 2)
                             (/ (.-height el-rect) 2))
            target-scroll (- (+ current-scroll relative-top) center-offset)]
        (.scrollTo container #js {:top target-scroll :behavior "smooth"})))))

(defn scroll-to-element-top!
  [element-id container]
  (when-let [el (.getElementById js/document element-id)]
    (when container
      (let [el-rect (.getBoundingClientRect el)
            container-rect (.getBoundingClientRect container)
            relative-top (- (.-top el-rect) (.-top container-rect))
            target-scroll (- (+ (.-scrollTop container) relative-top) 8)]
        (.scrollTo container #js {:top target-scroll :behavior "smooth"})))))

(defn scroll-to-position!
  [container top]
  (when (and container top)
    (.scrollTo container #js {:top top :behavior "auto"})))

(defn execute-scroll-intent!
  "Execute the current scroll intent and clear it. Returns true if scroll was
   executed. While there are no messages (a conversation is still loading) the
   intent waits for them."
  [app-state container]
  (let [intent (get-in @app-state [:chat :scroll-intent])]
    (when (and intent (seq (get-in @app-state [:chat :messages])))
      (case (:type intent)
        :bottom (scroll-to-bottom! container)
        :ai-top (scroll-to-element-top! "latest-ai-response" container)
        ;; A conversation can match by its title alone
        :search-match (if (.getElementById js/document "active-search-match")
                        (scroll-to-element! "active-search-match" container)
                        (scroll-to-bottom! container))
        :position (scroll-to-position! container (:top intent))
        nil)
      (clear-scroll-intent! app-state)
      true)))

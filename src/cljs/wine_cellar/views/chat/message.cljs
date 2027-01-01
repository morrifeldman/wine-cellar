(ns wine-cellar.views.chat.message
  (:require [clojure.string :as string]
            [reagent.core :as r]
            [reagent-mui.material.box :refer [box]]
            [reagent-mui.material.button :refer [button]]
            [reagent-mui.material.circular-progress :refer [circular-progress]]
            [reagent-mui.material.fade :refer [fade]]
            [reagent-mui.material.paper :refer [paper]]
            [reagent-mui.material.typography :refer [typography]]
            [reagent-mui.material.icon-button :refer [icon-button]]
            [reagent-mui.material.tooltip :refer [tooltip]]
            [reagent-mui.icons.arrow-downward :refer [arrow-downward]]
            [reagent-mui.icons.call-split :refer [call-split]]
            [reagent-mui.icons.edit :refer [edit]]
            [reagent-mui.icons.close :refer [close]]
            [reagent-mui.icons.save :refer [save]]
            [wine-cellar.api :as api]
            [wine-cellar.nav :as nav]
            [wine-cellar.views.chat.utils :as chat-utils :refer
             [escape-regex execute-scroll-intent!]]))

(def ^:private edit-icon-size "0.8rem")
(def ^:private edit-button-spacing 4)

(defn- highlight-text
  [text search-term is-user global-offset current-match-idx]
  (if (or (string/blank? text) (string/blank? search-term))
    text
    (let [escaped (escape-regex search-term)
          regex (js/RegExp. escaped "gi")
          matches (vec (.match text regex))]
      (if (empty? matches)
        text
        (let [parts (string/split text regex)]
          (into
           [:<>] ; This is a vector literal, not a string, so no escaping
                 ; needed here.
           (map-indexed
            (fn [idx part] ; This is a function definition, not a string.
              (if (< idx (count matches))
                (let [is-active? (= (+ global-offset idx) current-match-idx)]
                  [:<> part
                   [box
                    (cond-> {:component "span"
                             :sx {:backgroundColor (if is-active?
                                                     "warning.main"
                                                     (if is-user
                                                       "rgba(255,255,255,0.3)"
                                                       "warning.light"))
                                  :color (if is-active?
                                           "white"
                                           (if is-user "inherit" "black"))
                                  :fontWeight (if is-active? 700 "normal")
                                  :borderRadius "2px"
                                  :boxShadow (if is-active?
                                               "0 0 4px rgba(0,0,0,0.5)"
                                               "none")
                                  :px "2px"}}
                      is-active? (assoc :id "active-search-match"))
                    (nth matches idx)]])
                ; literal.
                part)) ; This is a string.
            parts)))))))

(defn- render-rich-text
  [text is-user search-term global-offset current-match-idx]
  (let [link-pattern #"\[([^\]]+)\]\(wine:(\d+)\)"] ; Regex literal, no
                                                    ; escaping issues.
    (if (string/blank? text)
      "" ; Empty string literal.
      (let [link-matches (re-seq link-pattern text)]
        (if (empty? link-matches)
          (highlight-text text
                          search-term
                          is-user
                          global-offset
                          current-match-idx)
          (let [split-regex (js/RegExp. "\\[[^\\]]+\\]\\(wine:\\d+\\)") ; Regex
                                                                        ; literal.
                parts (string/split text split-regex)
                ;; We need to track how many search matches we found in the
                ;; plain text parts to keep the global-offset accurate.
                ;; This is complex because highlight-text handles its own
                ;; internal mapping. For now, we assume search-term doesn't
                ;; overlap with link structure.
               ]
            (into
             [:<>] ; Vector literal.
             (first
              (reduce
               (fn [[elements offset] [idx part]] ; Function definition.
                 (let [escaped-term (escape-regex search-term)
                       match-count
                       (if (seq search-term)
                         (count (vec (.match part
                                             (js/RegExp. escaped-term "gi")))) ; Regex
                                                                               ; literal.
                         0)
                       highlighted-part (highlight-text part
                                                        search-term
                                                        is-user
                                                        offset
                                                        current-match-idx)
                       new-elements
                       (if (< idx (count link-matches))
                         (let [[_ link-text wine-id] (nth link-matches idx)]
                           (conj elements
                                 [:<> highlighted-part ; Vector literal.
                                  [typography ; Vector literal.
                                   {:component "span" ; Map literal.
                                    :variant "body2"
                                    :sx {:color (if is-user
                                                  "secondary.light"
                                                  "primary.light")
                                         :textDecoration "underline"
                                         :cursor "pointer"
                                         :fontWeight 600
                                         :whiteSpace "nowrap"
                                         :lineHeight "inherit"
                                         :&:hover {:color (if is-user
                                                            "common.white"
                                                            "primary.main")}} ; Map
                                                                              ; literal.
                                    :on-click (fn [e]
                                                (.preventDefault e)
                                                (.stopPropagation e)
                                                ;; The wine page's URL
                                                ;; carries no ?chat, so the
                                                ;; chat closes here and
                                                ;; reopens on Back
                                                (nav/go-wine-detail!
                                                 (js/parseInt wine-id)))}
                                   link-text]])) ; Vector literal.
                         (conj elements highlighted-part))] ; Vector literal.
                   [new-elements (+ offset match-count)])) ; Vector literal.
               [[] global-offset] ; Vector literal.
               (map-indexed vector parts)))))))))) ; Vector literal.

(defn- context-divider
  [{:keys [wine_ids label]}]
  [box
   {:sx
    {:display "flex"
     :align-items "center"
     :gap 1
     :my 1.5
     :color "text.secondary"
     "&::before, &::after"
     {:content "\"\"" :flex 1 :borderTop "1px solid" :borderColor "divider"}}}
   [typography
    {:variant "caption"
     :sx {:fontSize "0.68rem" :letterSpacing "0.04em" :opacity 0.85}}
    (if (seq wine_ids)
      (str "Now discussing " label)
      "Summary only from here")]])

(defn message-bubble
  "Renders a single chat message bubble"
  [{:keys [text is-user timestamp id]} on-edit on-fork app-state global-offset
   last-ai-id]
  (let [search-term @(r/cursor app-state [:chat :local-search-term])
        current-match-idx (or @(r/cursor app-state [:chat :current-match-index])
                              0)]
    [box
     (cond-> {:sx {:display "flex"
                   :justify-content (if is-user "flex-end" "flex-start")
                   :mb 1}}
       (= id last-ai-id) (assoc :id "latest-ai-response"))
     [paper ; Vector literal.
      {:elevation 2
       :sx {:p 2
            :max-width "80%"
            :background-color (if is-user "primary.main" "container.main")
            :color (if is-user "background.default" "text.primary")
            :word-wrap "break-word"
            :white-space "pre-wrap"
            :border-radius 2
            :position "relative"} ; Map literal.
       :on-click (fn [_]
                   (when (string/blank? (.toString (.getSelection js/window)))
                     (on-edit id text)))}
      [typography ; Vector literal.
       {:variant "body2"
        :sx {:color "inherit"
             :white-space "pre-wrap"
             :word-wrap "break-word"
             :line-height 1.6}} ; Map literal.
       (render-rich-text text
                         is-user
                         search-term
                         global-offset
                         current-match-idx)]
      [box {:sx {:display "flex" :align-items "center" :gap 0.5 :mt 0.5}}
       (when timestamp
         [typography {:variant "caption" :sx {:opacity 0.7 :font-size "0.7em"}}
          (.toLocaleTimeString (js/Date. timestamp))])
       (when on-fork
         [tooltip
          {:title (if is-user
                    "Fork here and ask again"
                    "Fork a new conversation from here")}
          [icon-button
           {:size "small"
            :aria-label "Fork conversation"
            :sx {:p 0.25 :color "inherit" :opacity 0.7 :&:hover {:opacity 1}}
            :on-click (fn [e] (.stopPropagation e) (on-fork id))}
           [call-split {:sx {:font-size edit-icon-size}}]]])]
      (when (and is-user on-edit)
        [icon-button
         {:size "small"
          :sx {:position "absolute"
               :bottom edit-button-spacing
               :right edit-button-spacing
               :color "inherit"
               :opacity 0.7
               :&:hover {:opacity 1}}
          :on-click #(on-edit id text)}
         [edit {:sx {:font-size edit-icon-size}}]])
      (when (and (not is-user) (= :bar @(r/cursor app-state [:view])))
        (let [save-state @(r/cursor app-state [:chat :save-recipe])
              extracting? (and (:extracting? save-state)
                               (= (:message-id save-state) id))]
          [button
           {:size "small"
            :variant "outlined"
            :disabled extracting?
            :start-icon (r/as-element (if extracting?
                                        [circular-progress {:size 12}]
                                        [save {:fontSize "small"}]))
            :on-click (fn [e]
                        (.stopPropagation e)
                        (api/extract-recipe-from-message! app-state id text))
            :sx {:position "absolute"
                 :bottom 6
                 :right 6
                 :fontSize "0.65rem"
                 :color "secondary.main"
                 :borderColor "secondary.main"
                 :opacity 0.7
                 :&:hover {:opacity 1}
                 :textTransform "none"
                 :py 0.25
                 :px 0.75
                 :minWidth 0}} "Save Recipe"]))]]))
(defn attached-image-preview
  [image on-remove]
  [box ; Vector literal.
   {:sx
    {:mb 1 :p 1 :border "1px solid" :border-color "divider" :border-radius 1}} ; Map
                                                                               ; literal.
   [box ; Vector literal.
    {:sx {:display "flex"
          :justify-content "space-between"
          :align-items "center"
          :mb 1}} ; Map literal.
    [typography {:variant "caption" :color "text.secondary"} "Attached image:"] ; Vector
                                                                                ; literal.
    [icon-button ; Vector literal.
     {:size "small" :on-click on-remove :sx {:color "secondary.main"}} ; Map
                                                                       ; literal.
     [close {:sx {:font-size "0.8rem"}}]]] ; Vector literal.
   [box ; Vector literal.
    {:component "img"
     :src image
     :sx {:max-width "100%"
          :max-height "150px"
          :object-fit "contain"
          :border-radius 1}}]]) ; Map literal.

(defn- jump-to-bottom-button
  "Faint round arrow floating over the end of the messages, there only while
   the end is out of sight"
  [away-from-bottom? on-click]
  [fade {:in @away-from-bottom? :unmountOnExit true}
   [icon-button
    {:size "small"
     :aria-label "Scroll to bottom"
     :on-click on-click
     :sx {:position "absolute"
          :bottom 12
          :left "calc(50% - 18px)"
          :width 36
          :height 36
          :color "text.secondary"
          :background-color "rgba(0,0,0,0.45)"
          :border "1px solid rgba(255,255,255,0.15)"
          :&:hover {:background-color "rgba(0,0,0,0.65)"}}}
    [arrow-downward {:sx {:font-size "1.1rem"}}]]])

(defn list-view
  "Scrollable container for chat messages. Scroll behavior is controlled
   declaratively via [:chat :scroll-intent] in app-state."
  [messages on-edit on-fork app-state]
  (let [scroll-ref (r/atom nil)
        away-from-bottom? (r/atom false)
        note-position! #(when-let [el @scroll-ref]
                          (reset! away-from-bottom?
                            (chat-utils/away-from-bottom? el)))
        messages-atom messages
        edit-handler on-edit]
    (r/create-class
     {:component-did-mount note-position!
      :component-did-update
      (fn [_] (execute-scroll-intent! app-state @scroll-ref) (note-position!))
      :reagent-render
      (fn []
        (let [current-messages @messages-atom
              new-chat? (and (empty? current-messages)
                             (nil? @(r/cursor app-state
                                              [:chat :active-conversation-id])))
              search-term @(r/cursor app-state [:chat :local-search-term])
              ;; Read so that a new intent updates this component, which is
              ;; what carries it out
              _ @(r/cursor app-state [:chat :scroll-intent])
              prefix-match-counts
              (if (seq search-term)
                (let [escaped (escape-regex search-term)
                      regex (js/RegExp. escaped "gi")]
                  (first (reduce (fn [[acc total] msg]
                                   [(conj acc total)
                                    (+ total
                                       (count (vec (.match (or (:text msg) "")
                                                           regex))))])
                                 [[] 0]
                                 current-messages)))
                (repeat (count current-messages) 0))
              last-ai-id (->> current-messages
                              (filter #(not (:is-user %)))
                              last
                              :id)]
          [box {:sx {:position "relative"}}
           [box
            {:ref #(reset! scroll-ref %)
             :on-scroll (fn [e]
                          (note-position!)
                          (when @(r/cursor app-state [:chat :open?])
                            (swap! app-state assoc-in
                              [:chat :saved-scroll-pos]
                              (.. e -target -scrollTop))))
             ;; Short while there is nothing to read, so the filters, the
             ;; message box and the send button fit on a phone together
             :sx {:height (if new-chat? "88px" "360px")
                  :overflow-y "auto"
                  :p 2
                  :background-color "background.default"
                  :border "1px solid"
                  :border-color "divider"
                  :border-radius 1}}
            (if (empty? current-messages)
              [typography
               {:variant "body2"
                :sx {:text-align "center" :color "text.secondary" :mt 2}}
               (if (= :bar @(r/cursor app-state [:view]))
                 "Start a conversation about your bar..."
                 "Start a conversation about your wine cellar...")]
              (doall (for [[idx message] (map-indexed vector current-messages)]
                       (let [msg-id (:id message)
                             global-offset (nth prefix-match-counts idx)]
                         ^{:key msg-id}
                         [:<>
                          (when-let [note (and (:is-user message)
                                               (:context-note message))]
                            [context-divider note])
                          [message-bubble message edit-handler on-fork app-state
                           global-offset last-ai-id]]))))]
           [jump-to-bottom-button away-from-bottom?
            #(chat-utils/scroll-to-bottom! @scroll-ref "smooth")]]))})))

(ns wine-cellar.views.reports.core
  (:require [reagent.core :as r]
            [clojure.string :as string]
            [clojure.walk :as walk]
            [reagent-mui.material.box :refer [box]]
            [reagent-mui.material.paper :refer [paper]]
            [reagent-mui.material.typography :refer [typography]]
            [reagent-mui.material.divider :refer [divider]]
            [reagent-mui.material.button :refer [button]]
            [reagent-mui.material.icon-button :refer [icon-button]]
            [reagent-mui.material.circular-progress :refer [circular-progress]]
            [reagent-mui.material.card :refer [card]]
            [reagent-mui.material.card-content :refer [card-content]]
            [reagent-mui.material.card-media :refer [card-media]]
            [reagent-mui.material.grid :refer [grid]]
            ["react-markdown" :default ReactMarkdown]
            [wine-cellar.api :as api]
            [wine-cellar.nav :as nav]))

(defonce ^:private insights-el (atom nil))

(defonce ^:private scroll-positions (atom {}))

(defn- track-scroll!
  [el k]
  (.addEventListener el
                     "scroll"
                     #(swap! scroll-positions assoc k (.-scrollTop el))
                     #js {:passive true}))

(defn- restore-scroll!
  "The report's markdown and cards land a frame or two after the element does,
   so keep re-applying the offset until it sticks — and stop the moment the
   reader takes over."
  [el k]
  (when-let [target (get @scroll-positions k)]
    (let [tries (atom 10)
          give-up #(reset! tries 0)]
      (.addEventListener el "wheel" give-up #js {:once true :passive true})
      (.addEventListener el "touchmove" give-up #js {:once true :passive true})
      (letfn [(attempt []
                (when (pos? @tries)
                  (swap! tries dec)
                  (set! (.-scrollTop el) target)
                  (when (not= (.-scrollTop el) target)
                    (js/requestAnimationFrame attempt))))]
        (js/requestAnimationFrame attempt)))))

(defn- open-wine [_app-state id] (nav/go-wine-detail! id))

(defn- highlight-wine-card
  [wine on-view-wine]
  (when wine
    [card
     {:sx {:display "flex"
           :flexDirection "column"
           :height "100%"
           :cursor "pointer"
           :transition "transform 0.2s, box-shadow 0.2s"
           "&:hover" {:transform "translateY(-2px)" :boxShadow 4}}
      :on-click #(on-view-wine (:id wine))}
     (when (:label_thumbnail wine)
       [card-media
        {:component "img"
         :height "200"
         :image (:label_thumbnail wine)
         :alt (:name wine)}])
     [card-content
      [typography {:variant "h6" :component "div"}
       (or (:name wine) (:producer wine))]
      [typography {:variant "subtitle1" :color "text.secondary"}
       (:vintage wine)]
      [typography {:variant "body2" :color "text.secondary" :sx {:mt 1}}
       (str (:region wine) ", " (:country wine))]]]))

(defn- handle-selection
  [_app-state ids]
  (if (seq ids)
    (nav/go-selected-wines! ids)
    (js/console.warn "No IDs to select")))

(defn- markdown-components
  [app-state]
  {:h1 (fn [props]
         (r/as-element [typography
                        {:variant "h4"
                         :gutterBottom true
                         :color "secondary.main"
                         :sx {:mt 2 :mb 1}} (.. props -children)]))
   :h2 (fn [props]
         (r/as-element [typography
                        {:variant "h5"
                         :gutterBottom true
                         :color "secondary.main"
                         :sx {:mt 2 :mb 1}} (.. props -children)]))
   :h3 (fn [props]
         (r/as-element [typography
                        {:variant "h6" :gutterBottom true :sx {:mt 2 :mb 1}}
                        (.. props -children)]))
   :p (fn [props]
        (r/as-element [typography
                       {:variant "body1" :paragraph true :sx {:lineHeight 1.7}}
                       (.. props -children)]))
   :li (fn [props]
         (r/as-element [typography
                        {:component "li" :variant "body1" :sx {:ml 2}}
                        (.. props -children)]))
   :strong (fn [props]
             (r/as-element [typography
                            {:component "span"
                             :sx {:fontWeight "bold" :color "secondary.light"}}
                            (.. props -children)]))
   :em (fn [props]
         (r/as-element [typography {:component "span" :sx {:fontStyle "italic"}}
                        (.. props -children)]))
   :a (fn [props]
        (let [href (.. props -href)
              children (.. props -children)]
          (if (and href (string/starts-with? href "wine:"))
            (let [wine-id (js/parseInt (subs href 5))]
              (r/as-element [typography
                             {:component "span"
                              :variant "body1"
                              :sx {:color "primary.light"
                                   :textDecoration "underline"
                                   :cursor "pointer"
                                   :fontWeight 600
                                   "&:hover" {:color "primary.main"}}
                              :on-click (fn [e]
                                          (.preventDefault e)
                                          (.stopPropagation e)
                                          (open-wine app-state wine-id))}
                             children]))
            (r/as-element [:a {:href href} children]))))})

(defn- stat-card
  [color count label on-click]
  [paper
   {:sx {:p 2
         :textAlign "center"
         :height "100%"
         :cursor "pointer"
         :transition "transform 0.2s, box-shadow 0.2s"
         "&:hover" {:transform "translateY(-4px)"
                    :boxShadow 4
                    :bgcolor "rgba(255,255,255,0.05)"}}
    :on-click on-click} [typography {:variant "h3" :color color} count]
   [typography {:variant "subtitle2"} label]])

(defn- stat-grid
  [app-state data]
  [grid {:container true :spacing 2 :sx {:mb 4}}
   [grid {:item true :xs 6 :sm 4}
    [stat-card "info.main" (:recently-added-count data) "Recently Added"
     #(handle-selection app-state (:recently-added-ids data))]]
   [grid {:item true :xs 6 :sm 4}
    [stat-card "primary" (:drink-now-count data) "Drink Now"
     #(handle-selection app-state (:drink-now-ids data))]]
   [grid {:item true :xs 6 :sm 4}
    [stat-card "secondary" (:expiring-count data) "Expiring Soon"
     #(handle-selection app-state (:expiring-ids data))]]
   [grid {:item true :xs 6 :sm 4}
    [stat-card "error.main" (:past-prime-count data) "Past Prime"
     #(handle-selection app-state (:past-prime-ids data))]]
   [grid {:item true :xs 12 :sm 8}
    [stat-card "success.main" (:recent-activity-count data) "Recent Activity"
     #(handle-selection app-state (:recent-activity-ids data))]]])

(defn- report-body
  [app-state report]
  (let [raw-data (:summary_data @report)
        data (cond (map? raw-data) (walk/keywordize-keys raw-data)
                   (nil? raw-data) {}
                   :else (js->clj raw-data :keywordize-keys true))
        commentary (:ai_commentary @report)
        highlight (:highlight-wine data)]
    [:div
     [typography
      {:variant "subtitle1" :color "text.secondary" :gutterBottom true}
      (str "Report generated on " (:report_date @report))]
     (when (:ai-model data)
       [typography {:variant "caption" :color "text.secondary"}
        (str "Generated by " (:ai-model data))]) [divider {:sx {:my 2}}]
     [paper
      {:elevation 0
       :sx {:bgcolor "rgba(0,0,0,0.2)"
            :p 3
            :mb 4
            :borderRadius 2
            :border "1px solid rgba(255,255,255,0.1)"}}
      [:> ReactMarkdown
       {:components (markdown-components app-state)
        :urlTransform (fn [url] url)} commentary]] [stat-grid app-state data]
     (when highlight
       [box {:sx {:mb 4}}
        [typography {:variant "h5" :gutterBottom true} "Spotlight Wine"]
        [highlight-wine-card highlight #(open-wine app-state %)]])]))

(defn- report-paper
  [app-state report loading? {:keys [has-prev? has-next? prev-id next-id]}]
  (r/with-let
   [ref-fn
    (fn [el]
      (reset! insights-el el)
      (when el (track-scroll! el :insights) (restore-scroll! el :insights)))]
   [paper
    {:ref ref-fn
     :elevation 24
     :sx
     {:width "100%" :maxWidth "900px" :maxHeight "90vh" :overflow "auto" :p 4}}
    [box {:sx {:display "flex" :alignItems "center" :mb 2 :gap 0.5}}
     [icon-button
      {:sx {:opacity (if has-prev? 1 0.25) :color "text.secondary"}
       :disabled (not has-prev?)
       :on-click #(api/fetch-report-by-id app-state prev-id)}
      [:span {:style {:fontSize "1.5rem" :lineHeight 1}} "‹"]]
     [typography
      {:variant "h4" :color "primary.main" :sx {:fontWeight 600 :ml 1}}
      "🍷 Cellar Insights"]
     [icon-button
      {:sx {:opacity (if has-next? 1 0.25) :color "text.secondary"}
       :disabled (not has-next?)
       :on-click #(api/fetch-report-by-id app-state next-id)}
      [:span {:style {:fontSize "1.5rem" :lineHeight 1}} "›"]]
     [box {:sx {:flex 1}}]
     [button
      {:variant "text"
       :size "small"
       :color "secondary"
       :on-click #(do (api/fetch-latest-report app-state {:force? true})
                      (api/fetch-report-list app-state))} "Regenerate"]
     [icon-button
      {:sx {:color "text.secondary"}
       :on-click #(do (swap! app-state dissoc :report) (nav/replace-wines!))}
      [:span "✕"]]]
    (cond @loading? [box
                     {:sx {:display "flex"
                           :flexDirection "column"
                           :alignItems "center"
                           :p 8
                           :gap 2}} [circular-progress {:color "secondary"}]
                     [typography {:variant "body1" :color "text.secondary"}
                      "Consulting the sommelier..."]]
          @report [report-body app-state report]
          :else [typography {:color "error"} "Failed to load report."])]))

(defn report-modal
  [app-state]
  (let [report (r/cursor app-state [:report])
        loading? (r/cursor app-state [:loading-report?])
        prev-show (r/atom false)]
    (fn []
      (let [show? @(r/cursor app-state [:show-report?])]
        (when (and show? (not @prev-show))
          (reset! prev-show true)
          (api/fetch-report-list app-state))
        (when-not show? (reset! prev-show false))
        (when show?
          (let [report-list @(r/cursor app-state [:report-nav :list])
                current-id (:id @report)
                current-idx (when (seq report-list)
                              (first (keep-indexed
                                      (fn [i r] (when (= (:id r) current-id) i))
                                      report-list)))
                has-prev? (and current-idx
                               (< (inc current-idx) (count report-list)))
                has-next? (and current-idx (> current-idx 0))
                prev-id (when has-prev?
                          (:id (nth report-list (inc current-idx))))
                next-id (when has-next?
                          (:id (nth report-list (dec current-idx))))]
            [box
             {:sx {:position "fixed"
                   :top 0
                   :left 0
                   :width "100%"
                   :height "100%"
                   :bgcolor "rgba(0,0,0,0.5)"
                   :zIndex 1300
                   :display "flex"
                   :justifyContent "center"
                   :alignItems "center"
                   :p 2}}
             [report-paper app-state report loading?
              {:has-prev? has-prev?
               :has-next? has-next?
               :prev-id prev-id
               :next-id next-id}]]))))))

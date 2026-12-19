(ns wine-cellar.views.main
  (:require
    [wine-cellar.api :as api]
    [wine-cellar.nav :as nav]
    [wine-cellar.common :as common]
    [wine-cellar.views.bar.core :refer [bar-page]]
    [wine-cellar.views.wines.form :refer [wine-form]]
    [wine-cellar.views.admin.devices :refer [devices-page]]
    [wine-cellar.views.admin.sql :refer [sql-page]]
    [wine-cellar.views.components.ai-provider-toggle :as provider-toggle]
    [wine-cellar.views.wines.list :refer [wine-list]]
    [wine-cellar.views.wines.detail :refer [wine-details-section]]
    [wine-cellar.views.grape-varieties.list :refer [grape-varieties-page]]
    [wine-cellar.views.classifications.list :refer [classifications-page]]
    [wine-cellar.views.sensor-readings :refer [sensor-readings-panel]]
    [wine-cellar.views.blind-tastings.list :refer [blind-tastings-page]]
    [wine-cellar.views.blind-tastings.form :refer [blind-tasting-form-dialog]]
    [wine-cellar.views.blind-tastings.link-dialog :refer
     [link-blind-tasting-dialog]]
    [wine-cellar.views.reports.core :refer [report-modal]]
    [reagent-mui.material.box :refer [box]]
    [reagent-mui.material.paper :refer [paper]]
    [reagent-mui.material.button :refer [button]]
    [reagent-mui.material.icon-button :refer [icon-button]]
    [reagent-mui.material.typography :refer [typography]]
    [reagent-mui.material.menu :refer [menu]]
    [reagent-mui.material.menu-item :refer [menu-item]]
    [reagent-mui.material.list-item-icon :refer [list-item-icon]]
    [reagent-mui.material.divider :refer [divider]]
    [reagent-mui.material.tooltip :refer [tooltip]]
    [reagent.core :as r]
    [wine-cellar.views.components.banner :refer [dismissable-banner]]
    [wine-cellar.views.components.confirm :refer [confirm! confirm-dialog]]
    [reagent-mui.icons.add :refer [add]]
    [reagent-mui.icons.arrow-back :refer [arrow-back]]
    [reagent-mui.icons.more-vert :refer [more-vert]]
    [reagent-mui.icons.insights :refer [insights]]
    [reagent-mui.icons.bar-chart :refer [bar-chart]]
    [reagent-mui.icons.thermostat :refer [thermostat]]
    [reagent-mui.icons.local-bar :refer [local-bar]]
    [reagent-mui.icons.visibility-off :refer [visibility-off]]
    [wine-cellar.views.components.debug :refer [debug-sidebar]]
    [wine-cellar.views.chat.core :refer [wine-chat]]
    [wine-cellar.portal-debug :as pd]
    [wine-cellar.version :as version]
    [wine-cellar.utils.filters]))

(defn- mobile?
  []
  (boolean (and (exists? js/navigator)
                (pos? (or (.-maxTouchPoints js/navigator) 0)))))

(defn- back-to-wine-list-button
  []
  [button {:variant "outlined" :color "primary" :on-click #(nav/go-wines!)}
   "Back to Wine List"])

(defn- page-with-back-button
  [{:keys [title content]}]
  [:div
   [box {:sx {:display "flex" :justifyContent "space-between" :mb 2}}
    (when title [typography {:variant "h5"} title]) [back-to-wine-list-button]]
   content])

(defn- regenerate-menu-item
  [app-state close-menu! {:keys [flag api-fn label running-label noun]}]
  [menu-item
   {:disabled @(r/cursor app-state [flag])
    :on-click
    (fn []
      (close-menu!)
      (let [filtered-count
            (count (wine-cellar.utils.filters/filtered-sorted-wines app-state))]
        (confirm! app-state
                  {:title (str "Regenerate " noun "?")
                   :message (str "Regenerate " noun
                                 " for " filtered-count
                                 " currently visible wines? This may take"
                                 " several minutes and uses AI API credits.")
                   :confirm-label "Regenerate"
                   :on-confirm #(api-fn app-state)})))}
   (if @(r/cursor app-state [flag]) running-label label)])

(defn- job-progress-card
  [app-state {:keys [flag job-type running-text starting-text]}]
  (let [running? @(r/cursor app-state [flag])
        progress @(r/cursor app-state [:job-progress])
        relevant-progress (when (= (:job-type progress) job-type) progress)]
    (when running?
      [paper
       {:elevation 3 :sx {:p 2 :mb 3 :bgcolor "info.light" :color "info.dark"}}
       (if relevant-progress
         (let [processed (or (:progress relevant-progress) 0)
               total (max 0 (or (:total relevant-progress) 0))
               raw (if (pos? total) (* 100 (/ processed total)) 0)
               percent (-> raw
                           (js/Math.max 0)
                           (js/Math.min 100))
               status (:status relevant-progress)
               retry-attempt (:retry-attempt relevant-progress)
               retry-max (:retry-max relevant-progress)
               retry-delay-ms (:retry-delay relevant-progress)
               retry-seconds (when retry-delay-ms
                               (js/Math.round (/ retry-delay-ms 1000)))]
           [box
            [typography {:variant "body1"}
             (str running-text " " processed "/" total " wines processed")]
            (when (= status "retrying")
              [typography {:variant "body2" :sx {:mt 0.5 :fontStyle "italic"}}
               (str "Retrying status check"
                    (when (and retry-attempt retry-max)
                      (str " (attempt " retry-attempt "/" retry-max ")"))
                    (when retry-seconds (str " in " retry-seconds "s")))])
            [box {:sx {:width "100%" :mt 1}}
             [box
              {:sx {:width (str percent "%")
                    :height 8
                    :bgcolor "info.main"
                    :borderRadius 1}}]]])
         [typography {:variant "body1"} starting-text])])))

(defn- admin-actions
  "The admin menu's actions, top to bottom. A map is a plain item (the menu
  closes, then act runs); a vector is rendered as given."
  [app-state close-menu!]
  (let [debugging? (pd/debugging?)
        {verbose? :enabled? verbose-updating? :updating?}
        @(r/cursor app-state [:verbose-logging])
        timers-busy? @(r/cursor app-state [:reextracting-recipe-timers?])
        confirming (fn [opts] #(confirm! app-state opts))]
    (cond-> [{:label "Devices" :act nav/go-devices!}
             {:label "Grape Varieties" :act nav/go-grape-varieties!}
             {:label "Classifications" :act nav/go-classifications!}
             {:label "SQL Query" :act nav/go-admin-sql!}
             {:label (if @(r/cursor app-state [:show-debug-controls?])
                       "Hide Debug Controls"
                       "Show Debug Controls")
              :act #(swap! app-state update :show-debug-controls? not)}
             {:label
              (if debugging? "Stop Portal Debugging" "Start Portal Debugging")
              :act #(pd/toggle-debugging! app-state)}
             {:label (str (if verbose? "Disable" "Enable")
                          " verbose backend logging"
                          (when verbose-updating? "…"))
              :disabled? verbose-updating?
              :act #(api/set-verbose-logging-state app-state (not verbose?))}]
      debugging? (into [{:label "Open Portal" :act pd/reconnect-if-needed}
                        {:label "Tap> app-state" :act #(tap> app-state)}
                        {:label "Watch App State"
                         :act #(pd/watch-app-state app-state)}
                        {:label "Unwatch App State"
                         :act #(pd/unwatch-app-state app-state)}])
      :always
      (into
       [{:label (if @(r/cursor app-state [:show-verification-checkboxes?])
                  "Hide Verification Checkboxes"
                  "Show Verification Checkboxes")
         :act #(swap! app-state update :show-verification-checkboxes? not)}
        {:label "Mark All Wines Unverified"
         :act (confirming
               {:title "Mark all wines unverified?"
                :message "You will then need to verify each wine individually."
                :confirm-label "Mark unverified"
                :on-confirm #(api/mark-all-wines-unverified app-state)})}
        {:label
         (if timers-busy? "Re-reading Recipe Timers..." "Re-read Recipe Timers")
         :disabled? timers-busy?
         :act
         (confirming
          {:title "Re-read recipe timers?"
           :message
           "This replaces the stir and shake timers on every recipe and uses AI API credits."
           :confirm-label "Re-read"
           :on-confirm #(api/reextract-recipe-timers app-state)})}
        ^{:key "regen-windows"}
        [regenerate-menu-item app-state close-menu!
         {:flag :regenerating-drinking-windows?
          :api-fn api/regenerate-filtered-drinking-windows
          :noun "drinking windows"
          :label "Regenerate Filtered Drinking Windows"
          :running-label "Regenerating Drinking Windows..."}]
        ^{:key "regen-summaries"}
        [regenerate-menu-item app-state close-menu!
         {:flag :regenerating-wine-summaries?
          :api-fn api/regenerate-filtered-wine-summaries
          :noun "wine summaries"
          :label "Regenerate Filtered Wine Summaries"
          :running-label "Regenerating Wine Summaries..."}]
        {:label "Logout" :act api/logout :sx {:color "secondary.main"}}
        {:label "🔥 Reset Database"
         :sx {:color "error.main"}
         :act
         (confirming
          {:title "Reset the database?"
           :message
           "This DELETES ALL DATA and recreates the database schema. It cannot be undone."
           :confirm-label "Delete everything"
           :danger? true
           :on-confirm #(api/reset-database app-state)})}]))))

(defn admin-menu-items
  [app-state close-menu!]
  [:<>
   ;; Version info
   [menu-item
    {:disabled true
     :sx {:fontSize "0.875rem" :color "text.secondary" :fontFamily "monospace"}}
    (version/version-string)] [divider]
   (let [provider @(r/cursor app-state [:ai :provider])
         models @(r/cursor app-state [:ai :models])
         model (get models provider)]
     [menu-item
      {:on-click #(provider-toggle/toggle-provider! app-state)
       :sx {:display "flex"
            :flex-direction "column"
            :align-items "flex-start"
            :gap 0.5}}
      [:div
       {:style {:display "flex" :justify-content "space-between" :width "100%"}}
       [:span "AI Provider"]
       [:span {:style {:fontSize "0.85rem" :fontWeight 600}}
        (common/provider-label provider)]]
      (when model
        [:div
         {:style {:align-self "flex-end"
                  :fontSize "0.75rem"
                  :color "rgba(255, 255, 255, 0.7)"
                  :font-family "monospace"}} model])]) [divider]
   (for [item (admin-actions app-state close-menu!)]
     (if (map? item)
       (let [{:keys [label act disabled? sx]} item]
         ^{:key label}
         [menu-item
          {:disabled (boolean disabled?)
           :sx sx
           :on-click (fn [] (close-menu!) (act))} label])
       item))])

(defn admin-menu
  [app-state]
  (let [anchor-el (r/atom nil)]
    (fn [] [box
            [button
             {:variant "outlined"
              :color "primary"
              :on-click #(do (reset! anchor-el (.-currentTarget %))
                             (version/fetch-version!)
                             (api/fetch-model-info app-state))} "Admin"]
            [menu
             {:anchor-el @anchor-el
              :open (boolean @anchor-el)
              :on-close #(reset! anchor-el nil)}
             (admin-menu-items app-state #(reset! anchor-el nil))]])))

(defn more-menu
  [app-state]
  (let [anchor-el (r/atom nil)]
    (fn []
      [box
       [icon-button
        {:on-click #(do (reset! anchor-el (.-currentTarget %))
                        (version/fetch-version!)
                        (api/fetch-model-info app-state))
         :size "large"
         :color "primary"
         :aria-label "More"} [more-vert]]
       [menu
        {:anchor-el @anchor-el
         :open (boolean @anchor-el)
         :on-close #(reset! anchor-el nil)}
        ;; Main Actions
        [menu-item {:on-click (fn [] (reset! anchor-el nil) (nav/go-insights!))}
         [list-item-icon [insights {:fontSize "small" :color "primary"}]]
         "Insights"]
        [menu-item
         {:on-click (fn [] (reset! anchor-el nil) (nav/open-modal! :stats))}
         [list-item-icon [bar-chart {:fontSize "small" :color "primary"}]]
         "Stats"]
        [menu-item {:on-click (fn [] (reset! anchor-el nil) (nav/go-sensors!))}
         [list-item-icon [thermostat {:fontSize "small" :color "primary"}]]
         "Sensors"]
        [menu-item
         {:on-click (fn [] (reset! anchor-el nil) (nav/go-blind-tastings!))}
         [list-item-icon [visibility-off {:fontSize "small" :color "primary"}]]
         "Blind Tastings"] [divider]
        [typography
         {:variant "caption"
          :sx {:px 2
               :py 1
               :display "block"
               :color "text.secondary"
               :fontWeight 600
               :letterSpacing "0.1em"}} "ADMIN"]
        ;; Admin Items (flattened)
        (admin-menu-items app-state #(reset! anchor-el nil))]])))

(defn new-wine-or-list
  [app-state]
  (let [show-form? @(r/cursor app-state [:show-wine-form?])]
    (if (mobile?)
      [icon-button
       {:variant "contained"
        :color "primary"
        :sx {:bgcolor "primary.main"
             "&:hover" {:bgcolor "primary.dark"}
             :color "background.default" ;; Dark text/icon on light primary
             :width 48
             :height 48
             :boxShadow 3}
        :on-click #(if show-form? (nav/go-wines!) (nav/go-add-wine!))}
       (if show-form? [arrow-back] [add])]
      [tooltip
       {:title (if show-form? "Show Wine List" "Add New Wine")
        :placement "right"
        :arrow true}
       [button
        {:size "small"
         :sx {:color "text.secondary" :minWidth 0 :p 0.5}
         :on-click #(if show-form? (nav/go-wines!) (nav/go-add-wine!))}
        (if show-form?
          [arrow-back {:fontSize "small"}]
          [add {:fontSize "small"}])]])))

(defn- bar-button
  [app-state]
  (let [active? (= @(r/cursor app-state [:view]) :bar)]
    [icon-button
     {:on-click #(nav/go-bar!)
      :size "large"
      :color "primary"
      :aria-label "Bar"
      :sx {:bgcolor (when active? "rgba(232,195,200,0.12)")}} [local-bar]]))

(defn top-controls
  [app-state]
  [box
   {:sx {:display "flex"
         :justifyContent "space-between"
         :alignItems "center"
         :mb {:xs 2 :sm 3}}}
   ;; Left side
   [new-wine-or-list app-state]
   ;; Right side
   (if (mobile?)
     [box {:sx {:display "flex" :gap 1 :alignItems "center"}}
      [bar-button app-state] [more-menu app-state]]
     (let [current-view @(r/cursor app-state [:view])]
       [box {:sx {:display "flex" :gap 1 :alignItems "center"}}
        [button
         {:variant "outlined" :color "primary" :onClick #(nav/go-insights!)}
         "Insights"]
        [button
         {:variant "outlined"
          :color "primary"
          :onClick #(nav/open-modal! :stats)} "Stats"]
        [button
         {:variant (if (= current-view :sensor-readings) "contained" "outlined")
          :color "primary"
          :onClick #(nav/go-sensors!)} "Sensors"]
        [button
         {:variant (if (= current-view :blind-tastings) "contained" "outlined")
          :color "primary"
          :startIcon (r/as-element [visibility-off {:color "inherit"}])
          :onClick #(nav/go-blind-tastings!)} "Blind"]
        [button
         {:variant (if (= current-view :bar) "contained" "outlined")
          :color "primary"
          :startIcon (r/as-element [local-bar {:color "inherit"}])
          :onClick #(nav/go-bar!)} "Bar"] [admin-menu app-state]]))])

(defn main-app
  [app-state]
  (let [view @(r/cursor app-state [:view])]
    ;; The extra bottom padding keeps the last card clear of the chat
    ;; button.
    [box
     {:sx {:px {:xs 2 :sm 3}
           :pt {:xs 1.5 :sm 3}
           :pb 10
           :maxWidth "1200px"
           :mx "auto"}}
     (when-let [{:keys [version]} @(r/cursor app-state [:update-available])]
       [paper
        {:elevation 3
         :sx {:p 2 :mb 3 :bgcolor "warning.light" :color "warning.dark"}}
        [box {:sx {:display "flex" :flexDirection "column" :gap 1}}
         [typography {:variant "body1" :sx {:fontWeight 600}}
          "A new version of the app is available."]
         (when version
           [typography {:variant "body2"}
            (str "Loaded version will update to "
                 version
                 " when you refresh.")])
         [box {:sx {:display "flex" :gap 1 :flexWrap "wrap"}}
          [button
           {:variant "contained"
            :color "warning"
            :onClick #(.reload js/location)} "Reload Now"]
          [button
           {:variant "outlined"
            :color "warning"
            :onClick #(swap! app-state dissoc :update-available)}
           "Remind Me Later"]]]])
     (when-let [error @(r/cursor app-state [:error])]
       [dismissable-banner
        {:text error
         :severity "error"
         :aria-label "Dismiss error"
         :on-dismiss #(swap! app-state dissoc :error)}])
     (when-let [success @(r/cursor app-state [:success])]
       [dismissable-banner
        {:text success
         :severity "success"
         :aria-label "Dismiss success"
         :on-dismiss #(swap! app-state dissoc :success)}])
     [job-progress-card app-state
      {:flag :regenerating-drinking-windows?
       :job-type :drinking-window
       :running-text "🍷 Regenerating drinking windows..."
       :starting-text "🍷 Starting drinking window regeneration..."}]
     [job-progress-card app-state
      {:flag :regenerating-wine-summaries?
       :job-type :wine-summary
       :running-text "📝 Regenerating wine summaries..."
       :starting-text "📝 Starting wine summary regeneration..."}]
     (cond (= view :bar) [bar-page app-state]
           (= view :grape-varieties) [:div [grape-varieties-page app-state]
                                      [button
                                       {:variant "outlined"
                                        :color "primary"
                                        :on-click #(nav/go-wines!)
                                        :sx {:mt 2}} "Back to Wine List"]]
           (= view :classifications) [classifications-page app-state]
           (= view :sensor-readings)
           [page-with-back-button
            {:title "Sensors" :content [sensor-readings-panel app-state]}]
           (= view :devices) [page-with-back-button
                              {:title "Devices"
                               :content [devices-page app-state]}]
           (= view :sql) [page-with-back-button
                          {:title "Admin: SQL" :content [sql-page]}]
           (= view :blind-tastings)
           [:div
            [page-with-back-button {:content [blind-tastings-page app-state]}]
            [blind-tasting-form-dialog app-state]
            [link-blind-tasting-dialog app-state]]
           ;; Wine views
           @(r/cursor app-state [:selected-wine-id])
           [:div [wine-details-section app-state]]
           @(r/cursor app-state [:show-wine-form?])
           [:div [top-controls app-state] [wine-form app-state]]
           :else [:div [top-controls app-state] [wine-list app-state]])
     (when @(r/cursor app-state [:show-debug-controls?])
       [debug-sidebar app-state]) [report-modal app-state] [wine-chat app-state]
     [confirm-dialog app-state]]))

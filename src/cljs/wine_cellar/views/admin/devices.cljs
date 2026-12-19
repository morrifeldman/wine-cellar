(ns wine-cellar.views.admin.devices
  (:require [wine-cellar.views.components.placeholders :refer [empty-state]]
            [reagent.core :as r]
            [reagent-mui.material.box :refer [box]]
            [reagent-mui.material.paper :refer [paper]]
            [reagent-mui.material.typography :refer [typography]]
            [reagent-mui.material.button :refer [button]]
            [wine-cellar.views.components.text-field :refer [text-field]]
            [reagent-mui.material.chip :refer [chip]]
            [reagent-mui.material.stack :refer [stack]]
            [reagent-mui.material.divider :refer [divider]]
            [wine-cellar.api :as api]
            [wine-cellar.views.components.confirm :refer [confirm!]]))

(defn status-chip
  [status]
  (let [status-str (or status "unknown")
        color (case status-str
                "active" "success"
                "pending" "warning"
                "blocked" "default"
                "default")]
    [chip {:label status-str :color color :variant "outlined"}]))

(defn- sensor-config-editor
  "Inline editor for sensor labels. Shows discovered addresses from sensor_config
  and allows assigning labels."
  [_device_id sensor_config app-state]
  (let [local-config (r/atom (or sensor_config {}))]
    (fn [device_id _sensor_config _app-state]
      (let [addrs (sort (map name (keys @local-config)))]
        (when (seq addrs)
          [box {:sx {:mt 1}} [divider {:sx {:my 1}}]
           [typography {:variant "caption" :sx {:color "text.secondary"}}
            "Sensor labels"]
           (for [addr addrs]
             ^{:key addr}
             [stack
              {:direction "row" :spacing 1 :alignItems "center" :sx {:mt 0.5}}
              [typography
               {:variant "body2" :sx {:fontFamily "monospace" :minWidth 120}}
               addr]
              [text-field
               {:label "Label"
                :size "small"
                :value (or (get-in @local-config [(keyword addr) :label]) "")
                :on-change #(swap! local-config assoc-in
                              [(keyword addr) :label]
                              (.. % -target -value))
                :sx {:minWidth 160}}]])
           [button
            {:variant "outlined"
             :size "small"
             :sx {:mt 1}
             :on-click #(api/update-device-sensor-config app-state
                                                         device_id
                                                         @local-config)}
            "Save labels"]])))))

(defn device-row
  [_device app-state]
  (let [claim (r/atom "")]
    (fn [{:keys [device_id status last_seen token_expires_at firmware_version
                 sensor_config]} _app-state]
      [paper {:sx {:p 2 :mb 1}}
       [stack
        {:direction "row" :spacing 2 :alignItems "center" :flexWrap "wrap"}
        [typography {:variant "subtitle1" :sx {:fontWeight 600}} device_id]
        [status-chip status]
        (when firmware_version
          [chip {:label (str "fw " firmware_version) :size "small"}])
        (when last_seen
          [chip
           {:label (str "last " last_seen) :size "small" :variant "outlined"}])
        (when token_expires_at
          [chip
           {:label (str "exp " token_expires_at)
            :size "small"
            :variant "outlined"}])]
       [stack {:direction "row" :spacing 1 :sx {:mt 1} :alignItems "center"}
        [text-field
         {:label "Claim code"
          :size "small"
          :value @claim
          :on-change #(reset! claim (.. % -target -value))
          :disabled (or (= status "active") (= status "blocked"))
          :sx {:minWidth 180}}]
        (when (not= status "blocked")
          [button
           {:variant "contained"
            :size "small"
            :disabled (= status "active")
            :on-click #(api/approve-device app-state device_id @claim)}
           "Approve"])
        [button
         {:variant (if (= status "blocked") "outlined" "text")
          :size "small"
          :color (if (= status "blocked") "success" "error")
          :on-click #(if (= status "blocked")
                       (api/unblock-device app-state device_id)
                       (api/block-device app-state device_id))}
         (if (= status "blocked") "Unblock" "Block")]
        [button
         {:variant "text"
          :size "small"
          :color "error"
          :on-click #(confirm!
                      app-state
                      {:title (str "Delete device " device_id "?")
                       :message "It will have to be claimed and approved again."
                       :confirm-label "Delete"
                       :danger? true
                       :on-confirm (fn []
                                     (api/delete-device app-state device_id))})}
         "Delete"]] [sensor-config-editor device_id sensor_config app-state]])))

(defn devices-page
  [app-state]
  (let [devices (or @(r/cursor app-state [:devices/list]) [])
        loading? @(r/cursor app-state [:devices/loading?])
        error @(r/cursor app-state [:devices/error])
        approve-error @(r/cursor app-state [:devices/approve-error])]
    [box {:sx {:maxWidth 900 :mx "auto" :my 3}}
     [typography {:variant "h5" :sx {:mb 2}} "Devices"]
     (when loading? [typography {:variant "body2"} "Loading…"])
     (when error
       [typography {:variant "body2" :color "error.main" :sx {:mb 1}} error])
     (when approve-error
       [typography {:variant "body2" :color "error.main" :sx {:mb 1}}
        approve-error])
     [stack {:spacing 1 :direction "row" :alignItems "center" :sx {:mb 2}}
      [button
       {:variant "outlined"
        :size "small"
        :on-click #(api/fetch-devices app-state)} "Refresh"]]
     (cond (and (not loading?) (seq devices))
           (for [d devices] ^{:key (:device_id d)} [device-row d app-state])
           (and (not loading?) (empty? devices)) [empty-state {:inline? true}
                                                  "No devices yet."]
           :else nil)]))

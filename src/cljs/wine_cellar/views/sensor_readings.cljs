(ns wine-cellar.views.sensor-readings
  (:require [wine-cellar.views.components.placeholders :refer [empty-state]]
            [reagent.core :as r]
            [wine-cellar.api :as api]
            [goog.object :as gobj]
            [reagent-mui.material.box :refer [box]]
            [reagent-mui.material.paper :refer [paper]]
            [reagent-mui.material.button :refer [button]]
            [reagent-mui.material.typography :refer [typography]]
            [reagent-mui.material.form-control :refer [form-control]]
            [reagent-mui.material.input-label :refer [input-label]]
            [reagent-mui.material.select :refer [select]]
            [reagent-mui.material.menu-item :refer [menu-item]]
            [reagent-mui.material.chip :refer [chip]]
            [reagent-mui.material.stack :refer [stack]]
            [reagent-mui.material.circular-progress :refer [circular-progress]]
            ["recharts" :refer
             [ResponsiveContainer LineChart Line XAxis YAxis CartesianGrid
              Tooltip Legend]]))

(def bucket-options
  [{:value "raw" :label "Every reading"} {:value "15m" :label "15 min"}
   {:value "1h" :label "1 hour"} {:value "6h" :label "6 hours"}
   {:value "1d" :label "1 day"}])

(def range-options
  [{:value :all :label "All time" :days nil}
   {:value :90d :label "90 days" :days 90}
   {:value :30d :label "30 days" :days 30} {:value :7d :label "7 days" :days 7}
   {:value :3d :label "3 days" :days 3} {:value :1d :label "24 hours" :days 1}])

(def ^:private raw-max-days
  "Longest range \"Every reading\" keeps: a reading every half minute is
  about 2,900 points a day, and much more than a few days of that is slow to
  draw and too dense to read."
  3)

(defn- range-days
  [range]
  (:days (some #(when (= (:value %) range) %) range-options)))

(defn- now-iso [] (.toISOString (js/Date.)))

(defn- iso-days-ago
  [days]
  (when days
    (let [d (js/Date.)]
      (.setDate d (- (.getDate d) days))
      (.toISOString d))))

(defn- load-sensor-data!
  [app-state]
  (let [{:keys [device-id bucket range]} @(r/cursor app-state
                                                    [:sensor-readings])
        from (iso-days-ago (range-days range))]
    (api/fetch-latest-sensor-readings app-state {:device-id device-id})
    (api/fetch-sensor-series
     app-state
     {:device-id device-id :bucket bucket :from from :to (now-iso)})))

(defn- device-options
  [latest-readings]
  (->> latest-readings
       (map :device_id)
       (remove nil?)
       distinct
       sort))

(defn- format-timestamp
  "Local date and time, e.g. \"Oct 10, 2026, 9:42 AM\". The date alone
  (and a UTC one at that) can't say whether a sensor is still reporting."
  [ts]
  (if ts
    (.toLocaleString (js/Date. ts)
                     "en-US"
                     #js {:month "short"
                          :day "numeric"
                          :year "numeric"
                          :hour "numeric"
                          :minute "2-digit"})
    "–"))

(defn- fahrenheit "Convert Celsius to Fahrenheit." [c] (+ (* 1.8 c) 32))

(defn- pressure-hpa->inhg
  "Convert hectopascals to inches of mercury."
  [hpa]
  (when (some? hpa) (* (js/Number hpa) 0.029529983071445)))

(defn- format-pressure
  [pressure-hpa]
  (if (some? pressure-hpa)
    (str (.toFixed (js/Number (pressure-hpa->inhg pressure-hpa)) 2) " inHg")
    "–"))

(defn- format-lux
  [lux]
  (if (some? lux) (str (.toFixed (js/Number lux) 0) " lx") "– lx"))

(defn- abbreviate-rom
  "Abbreviate a ROM address to last 4 hex chars for display."
  [addr]
  (let [s (str addr)] (if (> (count s) 4) (subs s (- (count s) 4)) s)))

(defn- sensor-label
  "Look up a human label for a sensor address from device sensor_config,
  falling back to abbreviated ROM address."
  [sensor-config addr]
  (or (get-in sensor-config [(keyword addr) :label])
      (get-in sensor-config [addr :label])
      (abbreviate-rom addr)))

(defn- temp-row
  "Render a single temperature sensor reading."
  [label celsius]
  (let [c (js/Number celsius)
        f (fahrenheit c)]
    [typography {:variant "body1" :key label}
     (str label ": " (.toFixed c 1) " °C / " (.toFixed f 1) " °F")]))

(defn- latest-card
  [{:keys [device_id measured_at temperatures humidity_pct pressure_hpa
           illuminance_lux battery_mv leak_detected]} sensor-config]
  [paper {:elevation 2 :sx {:p 2 :flex 1 :minWidth 240}}
   [stack {:spacing 0.5}
    [typography {:variant "subtitle2" :sx {:color "text.secondary"}}
     (or device_id "(unknown device)")]
    (if (and temperatures (seq temperatures))
      (let [entries (sort-by first temperatures)]
        [:<>
         (for [[addr celsius] entries]
           ^{:key (str addr)}
           [temp-row (sensor-label sensor-config (name addr)) celsius])])
      [typography {:variant "h6"} "–"])
    [typography {:variant "body2" :sx {:color "text.secondary"}}
     (str "Humidity "
          (or humidity_pct "–")
          "% | Pressure "
          (format-pressure pressure_hpa)
          " | Light "
          (format-lux illuminance_lux)
          " | Battery "
          (or battery_mv "–")
          " mV")]
    [typography {:variant "caption" :sx {:color "text.secondary"}}
     (str "Measured " (format-timestamp measured_at))]
    (when leak_detected
      [chip {:label "Leak detected" :color "error" :size "small"}])]])

(defn- time-tick-formatter
  "Dates on the x-axis, or times of day when the chart spans two days or less
  (a 24-hour chart labelled only with dates says nothing)."
  [chart-data]
  (let [ts (keep :bucket_ts chart-data)
        span-ms (if (seq ts) (- (apply max ts) (apply min ts)) 0)
        opts (if (<= span-ms (* 2 24 60 60 1000))
               #js {:hour "numeric" :minute "2-digit"}
               #js {:month "short" :day "numeric"})]
    (fn [value] (.toLocaleString (js/Date. value) "en-US" opts))))

(defn- format-bucket-ts
  [ts]
  (when ts
    (let [d (js/Date. ts)]
      (.toLocaleString d
                       "en-US"
                       #js {:month "short"
                            :day "numeric"
                            :year "numeric"
                            :hour "2-digit"
                            :minute "2-digit"}))))

(defn- swatch
  "A short stroke in a series' colour, so a tooltip value can be matched to
  its line."
  [color]
  [:span
   {:style {:display "inline-block"
            :width 14
            :height 3
            :marginLeft 8
            :verticalAlign "middle"
            :borderRadius 2
            :backgroundColor color}}])

(defn- tooltip-props
  "One tooltip for every chart: entries highest first, the same top-to-bottom
  order as the lines, each value followed by its line's colour. item-name,
  when given, renames an entry from its recharts item."
  [{:keys [unit decimals item-name]}]
  {:contentStyle #js {:backgroundColor "#2b0e16" :border "1px solid #f4f0eb"}
   :labelStyle #js {:color "#f4f0eb"}
   :itemStyle #js {:color "#f4f0eb"}
   :labelFormatter (fn [value] (or (format-bucket-ts value) value))
   :itemSorter (fn [item] (- (js/Number (.-value item))))
   :formatter (fn [v line-name item]
                #js [(r/as-element [:span
                                    (str (.toFixed (js/Number v) decimals) unit)
                                    [swatch (.-color item)]])
                     (if item-name (item-name item) line-name)])})

(defn- chart-lines
  [devices palette metric]
  (for [[idx device] (map-indexed vector devices)]
    ^{:key device}
    [:> Line
     {:type "monotone"
      :dataKey (fn [row]
                 (when (= device (gobj/get row "device_id"))
                   (let [v (gobj/get row (name metric))]
                     (when (some? v) (js/Number v)))))
      :name device
      :stroke (nth palette (mod idx (count palette)))
      :dot false
      :connectNulls true
      :isAnimationActive false}]))

(defn- chart
  [{:keys [data metric unit convert decimals autoscale?]}]
  (let [convert (or convert identity)
        convert-value (fn [v]
                        (-> v
                            js/Number
                            convert))
        decimals (or decimals 1)
        chart-data
        (->> data
             (map (fn [row]
                    (cond-> (assoc row
                                   :bucket_ts
                                   (.getTime (js/Date. (:bucket_start row))))
                      (some? (metric row)) (update metric convert-value))))
             vec)
        devices (->> chart-data
                     (map :device_id)
                     (remove nil?)
                     distinct
                     sort
                     vec)
        palette ["#8be9fd" "#ff79c6" "#f1fa8c" "#50fa7b" "#ffb86c" "#bd93f9"
                 "#ff5555" "#9aedfe"]]
    [:> ResponsiveContainer {:width "100%" :height 280}
     [:> LineChart
      {:data chart-data :margin (clj->js {:top 10 :right 30 :bottom 0 :left 0})}
      [:> CartesianGrid
       {:strokeDasharray "3 3" :stroke "rgba(255,255,255,0.12)"}]
      [:> XAxis
       {:dataKey "bucket_ts"
        :type "number"
        :scale "time"
        :domain #js ["dataMin" "dataMax"]
        :tick {:fill "#f4f0eb"}
        :axisLine {:stroke "#f4f0eb"}
        :tickFormatter (time-tick-formatter chart-data)}]
      [:> YAxis
       (cond-> {:tick {:fill "#f4f0eb"}
                :axisLine {:stroke "#f4f0eb"}
                :tickFormatter (fn [v]
                                 (let [n (js/Number v)]
                                   (str (.toFixed n decimals) unit)))}
         autoscale? (assoc :domain #js ["auto" "auto"]))]
      [:> Tooltip
       (tooltip-props {:unit unit
                       :decimals decimals
                       :item-name #(str (gobj/get (.-payload %) "device_id"))})]
      [:> Legend {:wrapperStyle #js {:color "#f4f0eb"}}]
      (chart-lines devices palette metric)]]))

(defn- bucket-select
  [app-state state]
  [form-control {:size "small" :sx {:minWidth 180}}
   [input-label {:id "bucket-label"} "Bucket size"]
   [select
    {:labelId "bucket-label"
     :value (or (:bucket state) "")
     :label "Bucket size"
     :onChange (fn [e]
                 (let [bucket (.. e -target -value)]
                   (swap! app-state update
                     :sensor-readings
                     (fn [sr]
                       (let [days (range-days (:range sr))]
                         (cond-> (assoc sr :bucket bucket)
                           ;; nil days is "All time"
                           (and (= "raw" bucket)
                                (or (nil? days) (> days raw-max-days)))
                           (assoc :range :1d)))))
                   (load-sensor-data! app-state)))}
    (for [{:keys [value label]} bucket-options]
      ^{:key value} [menu-item {:value value} label])]])

(defn- range-select
  [app-state state]
  [form-control {:size "small" :sx {:minWidth 180}}
   [input-label {:id "range-label"} "Range"]
   [select
    {:labelId "range-label"
     :value (or (some-> (:range state)
                        name)
                "all")
     :label "Range"
     :onChange (fn [e]
                 (swap! app-state assoc-in
                   [:sensor-readings :range]
                   (keyword (.. e -target -value)))
                 (load-sensor-data! app-state))}
    (for [{:keys [value label]} range-options]
      ^{:key value} [menu-item {:value (name value)} label])]])

(defn- device-select
  [app-state state devices]
  [form-control {:size "small" :sx {:minWidth 180}}
   [input-label {:id "device-label"} "Device"]
   [select
    {:labelId "device-label"
     :value (or (:device-id state) "all")
     :label "Device"
     :onChange (fn [e]
                 (let [val (.. e -target -value)
                       v (when (not= val "all") val)]
                   (swap! app-state assoc-in [:sensor-readings :device-id] v)
                   (load-sensor-data! app-state)))}
    [menu-item {:value "all"} "All devices"]
    (for [d devices] ^{:key d} [menu-item {:value d} d])]])

(defn- filters-row
  [app-state state devices loading?]
  [box {:sx {:display "flex" :gap 2 :alignItems "center" :flexWrap "wrap"}}
   [bucket-select app-state state] [range-select app-state state]
   [device-select app-state state devices]
   [button {:variant "outlined" :onClick #(load-sensor-data! app-state)}
    "Refresh"] (when loading? [circular-progress {:size 22}])])

(defn- latest-grid
  [latest device-sensor-configs]
  [box
   {:sx {:display "grid"
         :gridTemplateColumns "repeat(auto-fill, minmax(260px, 1fr))"
         :gap 2}}
   (for [reading latest]
     ^{:key (str (:device_id reading) (:measured_at reading))}
     [latest-card reading (get device-sensor-configs (:device_id reading))])])

(defn- collect-device-sensor-pairs
  "Distinct [device_id sensor_key] pairs across all series rows."
  [series]
  (->> series
       (mapcat (fn [row]
                 (for [sk (keys (:avg_temperatures row))]
                   [(:device_id row) (name sk)])))
       distinct
       (sort-by (fn [[d s]] [(str d) s]))
       vec))

(defn- pair-key [device sk] (str "temp_" device "_" sk))

(defn- temp-chart
  "Temperature chart with one line per (device, sensor) pair."
  [{:keys [series device-sensor-configs]}]
  (let [pairs (collect-device-sensor-pairs series)
        palette ["#8be9fd" "#ff79c6" "#f1fa8c" "#50fa7b" "#ffb86c" "#bd93f9"
                 "#ff5555" "#9aedfe"]
        multi-device? (> (count (distinct (map first pairs))) 1)
        line-name
        (fn [device sk]
          (let [label (sensor-label (get device-sensor-configs device) sk)]
            (if multi-device? (str (abbreviate-rom device) " · " label) label)))
        chart-data
        (->> series
             (map (fn [row]
                    (let [temps (:avg_temperatures row)
                          device (:device_id row)
                          base (assoc
                                (select-keys row [:bucket_start :device_id])
                                :bucket_ts
                                (.getTime (js/Date. (:bucket_start row))))]
                      (reduce-kv
                       (fn [r sk v]
                         (if (some? v)
                           (assoc r (pair-key device (name sk)) (fahrenheit v))
                           r))
                       base
                       temps))))
             vec)]
    [:> ResponsiveContainer {:width "100%" :height 280}
     [:> LineChart
      {:data chart-data :margin (clj->js {:top 10 :right 30 :bottom 0 :left 0})}
      [:> CartesianGrid
       {:strokeDasharray "3 3" :stroke "rgba(255,255,255,0.12)"}]
      [:> XAxis
       {:dataKey "bucket_ts"
        :type "number"
        :scale "time"
        :domain #js ["dataMin" "dataMax"]
        :tick {:fill "#f4f0eb"}
        :axisLine {:stroke "#f4f0eb"}
        :tickFormatter (time-tick-formatter chart-data)}]
      [:> YAxis
       {:tick {:fill "#f4f0eb"}
        :axisLine {:stroke "#f4f0eb"}
        :domain #js ["auto" "auto"]
        :tickFormatter (fn [v] (str (.toFixed (js/Number v) 1) "°F"))}]
      [:> Tooltip (tooltip-props {:unit "°F" :decimals 1})]
      [:> Legend {:wrapperStyle #js {:color "#f4f0eb"}}]
      (for [[idx [device sk]] (map-indexed vector pairs)]
        ^{:key (str device "_" sk)}
        [:> Line
         {:type "monotone"
          :dataKey (pair-key device sk)
          :name (line-name device sk)
          :stroke (nth palette (mod idx (count palette)))
          :dot false
          :connectNulls true
          :isAnimationActive false}])]]))

(defn- charts-panel
  [series device-sensor-configs]
  [paper {:elevation 3 :sx {:p 2}}
   [stack {:direction "column" :spacing 2}
    [typography {:variant "h6" :sx {:color "#f4f0eb"}} "Temperature (°F)"]
    [temp-chart {:series series :device-sensor-configs device-sensor-configs}]
    [typography {:variant "h6" :sx {:color "#f4f0eb"}} "Humidity"]
    [chart {:data series :metric :avg_humidity_pct :unit "%" :autoscale? true}]
    [typography {:variant "h6" :sx {:color "#f4f0eb"}} "Pressure (inHg)"]
    [chart
     {:data series
      :metric :avg_pressure_hpa
      :unit " inHg"
      :convert pressure-hpa->inhg
      :decimals 2
      :autoscale? true}]
    [typography {:variant "h6" :sx {:color "#f4f0eb"}} "Illuminance (lux)"]
    [chart
     {:data series :metric :avg_illuminance_lux :unit " lx" :decimals 0}]]])

(defn- device-sensor-configs
  "Build a map of device_id -> sensor_config from the devices list."
  [devices-list]
  (into {}
        (for [{:keys [device_id sensor_config]} devices-list
              :when sensor_config]
          [device_id sensor_config])))

(defn sensor-readings-panel
  [app-state]
  (let [state @(r/cursor app-state [:sensor-readings])
        latest (:latest state)
        series (sort-by :bucket_start (:series state))
        devices (device-options latest)
        devices-list (or @(r/cursor app-state [:devices/list]) [])
        dev-sensor-cfgs (device-sensor-configs devices-list)
        loading? (or (:loading-latest? state) (:loading-series? state))]
    (r/with-let
     [_ (do (load-sensor-data! app-state) (api/fetch-devices app-state))]
     [box {:sx {:display "flex" :flexDirection "column" :gap 2}}
      [filters-row app-state state devices loading?]
      (when (seq latest) [latest-grid latest dev-sensor-cfgs])
      (when (seq series) [charts-panel series dev-sensor-cfgs])
      (when (and (empty? latest) (empty? series) (not loading?))
        [empty-state
         "No sensor readings yet. Post data from your ESP32 sentinel to see charts here."])])))

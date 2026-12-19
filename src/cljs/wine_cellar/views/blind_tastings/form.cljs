(ns wine-cellar.views.blind-tastings.form
  (:require [clojure.string :as str]
            [reagent.core :as r]
            [reagent-mui.material.box :refer [box]]
            [reagent-mui.material.dialog :refer [dialog]]
            [reagent-mui.material.dialog-title :refer [dialog-title]]
            [reagent-mui.material.dialog-content :refer [dialog-content]]
            [reagent-mui.material.dialog-actions :refer [dialog-actions]]
            [reagent-mui.material.button :refer [button]]
            [reagent-mui.material.grid :refer [grid]]
            [reagent-mui.material.divider :refer [divider]]
            [reagent-mui.material.typography :refer [typography]]
            [wine-cellar.views.components.text-field :as mui-text-field]
            [reagent-mui.material.autocomplete :refer [autocomplete]]
            [reagent-mui.material.chip :refer [chip]]
            [wine-cellar.api :as api]
            [wine-cellar.common :as common :refer [wine-styles style->info]]
            [wine-cellar.utils.mui :refer [safe-js-props]]
            [wine-cellar.views.components.form :refer
             [bound-text-field date-field number-field select-field]]
            [wine-cellar.views.components.wset-shared :as wset-shared]
            [wine-cellar.views.components.wset-appearance :refer
             [wset-appearance-section]]
            [wine-cellar.views.components.wset-nose :refer [wset-nose-section]]
            [wine-cellar.views.components.wset-palate :refer
             [wset-palate-section]]
            [wine-cellar.views.components.wset-conclusions :refer
             [wset-conclusions-section]]))

(def ^:private wset-path [:blind-tastings :form :wset_data])

(defn- form-without-text
  "The form minus its free text — the WSET boxes and the producer guess read
   their own cursors, so typing in one re-renders just that box"
  [app-state]
  (-> @(r/cursor app-state [:blind-tastings :form])
      (update :wset_data
              #(not-empty (some-> %
                                  wset-shared/without-text
                                  (dissoc :guessed_producer))))))

(defn- guesses-section
  [app-state]
  (let [classifications (r/cursor app-state [:classifications])
        varieties (r/cursor app-state [:grape-varieties])
        country-options (r/reaction (->> @classifications
                                         (map :country)
                                         (remove nil?)
                                         distinct
                                         sort
                                         clj->js))
        variety-options (r/reaction (->> @varieties
                                         (map :name)
                                         sort
                                         clj->js))]
    (fn [app-state]
      (let [form-data (or (:wset_data @(r/track form-without-text app-state))
                          {})
            selected-country (:guessed_country form-data)
            region-options (->> @classifications
                                (filter #(or (empty? selected-country)
                                             (= (:country %) selected-country)))
                                (map :region)
                                (remove nil?)
                                distinct
                                sort
                                clj->js)]
        [box {:sx {:mt 3}}
         [typography {:variant "h6" :sx {:mb 2}} "Your Guesses"]
         [typography {:variant "body2" :color "text.secondary" :sx {:mb 2}}
          "Record your guesses before revealing the wine. These will be compared when you link this tasting to a wine."]
         [grid {:container true :spacing 2}
          [grid {:item true :xs 12}
           [autocomplete
            {:multiple true
             :freeSolo true
             :options @variety-options
             :value (clj->js (or (:guessed_varieties form-data) []))
             :onChange (fn [_ v]
                         (swap! app-state assoc-in
                           [:blind-tastings :form :wset_data :guessed_varieties]
                           (js->clj v)))
             :renderTags
             (fn [value getTagProps]
               (r/as-element
                [:<>
                 (map-indexed
                  (fn [idx v]
                    (let [props (js->clj (getTagProps #js {:index idx})
                                         :keywordize-keys
                                         true)]
                      [chip (merge {:label v :size "small"} props)]))
                  (js->clj value))]))
             :renderInput (fn [params]
                            (r/as-element
                             [mui-text-field/text-field
                              (merge (safe-js-props params)
                                     {:label "Guessed Varieties"
                                      :variant "outlined"
                                      :size "small"
                                      :fullWidth true
                                      :helperText
                                      "Type variety names, press Enter"})]))}]]
          [grid {:item true :xs 12 :sm 6}
           [autocomplete
            {:freeSolo true
             :options @country-options
             :value (or (:guessed_country form-data) "")
             ;; commit on selection/blur, not per keystroke
             :onChange (fn [_ v]
                         (swap! app-state assoc-in
                           [:blind-tastings :form :wset_data :guessed_country]
                           (js->clj v)))
             :onBlur (fn [e]
                       (swap! app-state assoc-in
                         [:blind-tastings :form :wset_data :guessed_country]
                         (.. e -target -value)))
             :renderInput (fn [params]
                            (r/as-element [mui-text-field/text-field
                                           (merge (safe-js-props params)
                                                  {:label "Guessed Country"
                                                   :variant "outlined"
                                                   :size "small"
                                                   :fullWidth true})]))}]]
          [grid {:item true :xs 12 :sm 6}
           [autocomplete
            {:freeSolo true
             :options region-options
             :value (or (:guessed_region form-data) "")
             ;; commit on selection/blur, not per keystroke
             :onChange (fn [_ v]
                         (swap! app-state assoc-in
                           [:blind-tastings :form :wset_data :guessed_region]
                           (js->clj v)))
             :onBlur (fn [e]
                       (swap! app-state assoc-in
                         [:blind-tastings :form :wset_data :guessed_region]
                         (.. e -target -value)))
             :renderInput (fn [params]
                            (r/as-element [mui-text-field/text-field
                                           (merge (safe-js-props params)
                                                  {:label "Guessed Region"
                                                   :variant "outlined"
                                                   :size "small"
                                                   :fullWidth true})]))}]]
          [grid {:item true :xs 12 :sm 6}
           [number-field
            {:label "Guessed Vintage"
             :fullWidth true
             :placeholder "YYYY"
             :min common/earliest-vintage
             :max (common/current-year)
             :value (or (:guessed_vintage form-data) "")
             :on-change (fn [val]
                          (let [parsed (js/parseInt val)]
                            (swap! app-state assoc-in
                              [:blind-tastings :form :wset_data
                               :guessed_vintage]
                              (if (js/isNaN parsed) nil parsed))))}]]
          [grid {:item true :xs 12 :sm 6}
           [bound-text-field app-state (conj wset-path :guessed_producer)
            {:label "Guessed Producer (optional)"}]]]]))))

(defn blind-tasting-form-dialog
  [app-state]
  (let [open? @(r/cursor app-state [:blind-tastings :show-form?])
        submitting? @(r/cursor app-state [:blind-tastings :submitting?])
        form-data (or @(r/track form-without-text app-state) {})
        wset-data (or (:wset_data form-data) {})
        selected-style (get wset-data :wset_wine_style "Red")
        style-info (style->info selected-style)
        close! #(swap! app-state update
                  :blind-tastings
                  (fn [s]
                    (-> s
                        (assoc :show-form? false)
                        (assoc :form {}))))
        handle-submit
        (fn []
          ;; the whole form, text included — form-data leaves the text out
          (let [form-data (or (get-in @app-state [:blind-tastings :form]) {})
                wset-data (or (:wset_data form-data) {})
                updated-wset (cond-> (assoc wset-data
                                            :note_type "wset_level_3"
                                            :version "1.0")
                               (str/blank? (:guessed_producer wset-data))
                               (dissoc :guessed_producer))
                note-data {:tasting_date (:tasting_date form-data)
                           :rating (when-let [r (:rating form-data)]
                                     (if (string? r) (js/parseInt r) r))
                           :wset_data updated-wset}]
            (api/create-blind-tasting app-state note-data)))]
    [dialog {:open open? :onClose close! :maxWidth "md" :fullWidth true}
     [dialog-title "New Blind Tasting"]
     [dialog-content {:sx {:pt 2}}
      [typography {:variant "body2" :color "text.secondary" :sx {:mb 3}}
       "Record your tasting notes without knowing the wine. You can link this to the actual wine later to see how well you guessed."]
      [grid {:container true :spacing 2}
       [grid {:item true :xs 12 :sm 6}
        [date-field
         {:label "Tasting Date"
          :required true
          :value (:tasting_date form-data)
          :on-change
          #(swap! app-state assoc-in [:blind-tastings :form :tasting_date] %)}]]
       [grid {:item true :xs 12 :sm 6}
        [number-field
         {:label "Rating (1-100)"
          :min (first common/rating-range)
          :max (second common/rating-range)
          :value (:rating form-data)
          :on-change #(swap! app-state assoc-in
                        [:blind-tastings :form :rating]
                        (js/parseInt %))}]]] [divider {:sx {:my 3}}]
      [typography {:variant "h6" :sx {:mb 2}} "WSET Tasting Notes"]
      [grid {:container true :spacing 2}
       [grid {:item true :xs 12}
        [select-field
         {:label "Wine Style (for Palate/Color)"
          :value selected-style
          :options (sort wine-styles)
          :required true
          :on-change #(swap! app-state assoc-in
                        [:blind-tastings :form :wset_data :wset_wine_style]
                        %)}]]
       [grid {:item true :xs 12}
        [wset-appearance-section
         {:appearance (get wset-data :appearance {})
          :style-info style-info
          :state app-state
          :path (conj wset-path :appearance)}]]
       [grid {:item true :xs 12}
        [wset-nose-section
         {:nose (get wset-data :nose {})
          :state app-state
          :path (conj wset-path :nose)}]]
       [grid {:item true :xs 12}
        [wset-palate-section
         {:palate (get wset-data :palate {})
          :style-info style-info
          :nose (get wset-data :nose {})
          :state app-state
          :path (conj wset-path :palate)}]]
       [grid {:item true :xs 12}
        [wset-conclusions-section
         {:conclusions (get wset-data :conclusions {})
          :state app-state
          :path (conj wset-path :conclusions)}]]] [guesses-section app-state]]
     [dialog-actions [button {:onClick close!} "Cancel"]
      [button
       {:variant "contained" :disabled submitting? :onClick handle-submit}
       (if submitting? "Saving..." "Save Blind Tasting")]]]))

(ns wine-cellar.views.components
  (:require [clojure.string :as str]
            [reagent.core :as r]
            [reagent-mui.material.button :refer [button]]
            [reagent-mui.material.box :refer [box]]
            [reagent-mui.material.chip :refer [chip]]
            [reagent-mui.material.menu :refer [menu]]
            [reagent-mui.material.menu-item :refer [menu-item]]
            [reagent-mui.material.list-item-icon :refer [list-item-icon]]
            [wine-cellar.views.components.form-dialog :refer [form-dialog]]
            [reagent-mui.material.autocomplete :refer [autocomplete]]
            [reagent-mui.icons.arrow-drop-up :refer [arrow-drop-up]]
            [reagent-mui.icons.arrow-drop-down :refer [arrow-drop-down]]
            [wine-cellar.views.components.text-field :refer [text-field]]
            [reagent-mui.material.icon-button :refer [icon-button]]
            [reagent-mui.icons.save :refer [save]]
            [reagent-mui.icons.cancel :refer [cancel]]
            [reagent-mui.icons.wine-bar :refer [wine-bar]]
            [reagent-mui.icons.opacity :refer [opacity]]
            [reagent-mui.icons.move-up :refer [move-up]]
            [reagent-mui.icons.inventory :refer [inventory] :rename
             {inventory inventory-icon}]
            [reagent-mui.material.typography :refer [typography]]
            [reagent-mui.material.circular-progress :refer [circular-progress]]
            [reagent-mui.material.input-adornment :refer [input-adornment]]
            [reagent-mui.icons.close :refer [close]]
            [reagent-mui.material.tooltip :as mui-tooltip]
            [wine-cellar.utils.formatting :as formatting]
            [wine-cellar.api :as api]
            [wine-cellar.common :as common]
            [wine-cellar.utils.mui :refer [safe-js-props]]))

;; Dot-separated inline layout
(defn dot-sep
  []
  [typography
   {:component "span" :sx {:color "text.secondary" :mx 0.75 :userSelect "none"}}
   "·"])

(defn dot-separated-row
  [& children]
  [box {:sx {:display "flex" :flexWrap "wrap" :alignItems "baseline"}}
   (for [[i child] (map-indexed vector children)]
     ^{:key i} [:<> (when (pos? i) [dot-sep]) child])])

;; One quiet rule for every section: the headings already say what each
;; section is, so colour-coding them only competed with the wine.
(def section-rule "rgba(232,195,200,0.22)")

(defn section-header
  "Icon + label header used in detail views (wines, spirits, recipes)."
  [icon-component label]
  [box
   {:sx {:display "flex"
         :alignItems "center"
         :mb 1.5
         :pb 0.75
         :borderBottom "1px solid rgba(255,255,255,0.06)"}}
   [box {:sx {:color "primary.dark" :display "flex" :mr 1}}
    [icon-component {:fontSize "small"}]]
   [typography
    {:variant "h6" :component "h2" :sx {:color "primary.light" :lineHeight 1.2}}
    label]])

(defn detail-section
  "Ruled, icon-headed section block. Children render below the header."
  [{:keys [icon label]} & children]
  [box {:sx {:mt 3 :borderLeft (str "2px solid " section-rule) :pl 1.5 :pb 2}}
   [section-header icon label] (into [:<>] children)])

;; Shared styles
;; The native date picker's calendar icon is dark on dark; lift it.
(def date-picker-sx
  {"& input[type=date]::-webkit-calendar-picker-indicator"
   {:filter "invert(0.7)" :opacity 0.7}})

(defn date-input
  "A full-width date field for dialogs. value, max and on-change are
   YYYY-MM-DD."
  [{:keys [label value max on-change]}]
  [text-field
   {:type "date"
    :label (or label "Date")
    :value (or value "")
    :fullWidth true
    :InputLabelProps {:shrink true}
    :InputProps {:inputProps (cond-> {} max (assoc :max max))}
    :onChange #(on-change (.. % -target -value))
    :sx date-picker-sx}])

(def form-field-style
  ;; The fill goes on the input itself: on the whole field it would also
  ;; sit behind the helper text as a grey slab.
  {:width "100%" "& .MuiInputBase-root" {:backgroundColor "container.main"}})

;; Helper components for quantity control

(defn oz-input-field
  "Whole-oz pour input. Native up/down arrows step by 1, min 1.
  Takes a reagent atom holding the current value as a string."
  [oz-atom {:keys [auto-focus? helper-text]}]
  [text-field
   {:value @oz-atom
    :type "number"
    :label "Pour size"
    :fullWidth true
    :autoFocus (boolean auto-focus?)
    :helperText helper-text
    :InputProps {:endAdornment (r/as-element [input-adornment {:position "end"}
                                              "oz"])
                 :inputProps {:step "1" :min "1"}}
    :onChange (fn [e] (reset! oz-atom (.. e -target -value)))}])

(defn- day-field
  "The day a bottle was drunk, poured or given. Often it's logged the next
   day, so yesterday is one tap away."
  [date]
  [box
   [date-input
    {:value @date :max (formatting/today-iso) :on-change #(reset! date %)}]
   [box {:sx {:display "flex" :gap 1 :mt 1}}
    (for [[label days-ago] [["Today" 0] ["Yesterday" 1]]
          :let [day (formatting/days-ago-iso days-ago)
                picked? (= day @date)]]
      ^{:key label}
      [chip
       {:label label
        :size "small"
        :color (if picked? "primary" "default")
        :variant (if picked? "filled" "outlined")
        :aria-pressed picked?
        :onClick #(reset! date day)}])]])

(defn- drink-notes-field
  [notes]
  [text-field
   {:value @notes
    :label "Notes (optional)"
    :fullWidth true
    :multiline true
    :rows 2
    :onChange (fn [e] (reset! notes (.. e -target -value)))}])

(defn- drink-details
  "What every kind of drink records: the day, and a note if there is one."
  [date notes]
  {:occurred_at date :notes (when-not (str/blank? notes) (str/trim notes))})

(defn- coravin-pour-dialog
  [app-state wine-id on-close]
  (r/with-let [oz (r/atom "2") date (r/atom (formatting/today-iso)) notes
               (r/atom "")]
              [form-dialog
               {:open? true
                :title "Coravin Pour"
                :on-close on-close
                :save-label "Pour"
                :save-disabled? (str/blank? @date)
                :on-save (fn []
                           (let [amount (js/parseFloat @oz)]
                             (when (and (not (js/isNaN amount)) (pos? amount))
                               (api/coravin-pour app-state
                                                 wine-id
                                                 amount
                                                 (drink-details @date @notes))
                               (on-close))))} [day-field date]
               [oz-input-field oz] [drink-notes-field notes]]))

(defn finish-bottle-dialog
  "Records the open Coravin bottle as finished."
  [app-state wine-id on-close]
  (r/with-let
   [date (r/atom (formatting/today-iso)) notes (r/atom "")]
   [form-dialog
    {:open? true
     :title "Finish Bottle"
     :on-close on-close
     :save-label "Finish"
     :save-disabled? (str/blank? @date)
     :on-save
     (fn []
       (api/finish-open-bottle app-state wine-id (drink-details @date @notes))
       (on-close))} [day-field date] [drink-notes-field notes]]))

(defn- bottles-field
  "How many bottles, out of `available`. Takes an atom holding a string."
  [bottles available]
  [text-field
   {:value @bottles
    :type "number"
    :label "Bottles"
    :fullWidth true
    :helperText (str "Up to " available " available")
    :InputProps {:inputProps {:step "1" :min "1" :max available}}
    :onChange (fn [e] (reset! bottles (.. e -target -value)))}])

(defn- take-out-dialog
  "Takes one or more of the cellar's sealed bottles out of it."
  [app-state wine-id available on-close]
  (r/with-let [bottles (r/atom "1")]
              (let [n (js/parseInt @bottles 10)]
                [form-dialog
                 {:open? true
                  :title "Take Out of Cellar"
                  :on-close on-close
                  :save-label "Take out"
                  :save-disabled? (not (<= 1 n available))
                  :on-save (fn []
                             (api/take-out-of-cellar app-state wine-id n)
                             (on-close))} [bottles-field bottles available]])))

(defn put-back-dialog
  "Returns one or more of the bottles taken out of the cellar to it."
  [app-state wine-id out on-close]
  (r/with-let [bottles (r/atom "1")]
              (let [n (js/parseInt @bottles 10)]
                [form-dialog
                 {:open? true
                  :title "Back to Cellar"
                  :on-close on-close
                  :save-label "Put back"
                  :save-disabled? (not (<= 1 n out))
                  :on-save (fn []
                             (api/take-out-of-cellar app-state wine-id (- n))
                             (on-close))} [bottles-field bottles out]])))

(defn put-back!
  "Returns the wine's one bottle that is out, or asks how many when there are
   more."
  [app-state wine ask!]
  (if (< 1 (common/out-count wine))
    (ask!)
    (api/take-out-of-cellar app-state (:id wine) -1)))

(defn drink-dialog
  "Records drinking one or more bottles (e.g. at a party)."
  [app-state wine-id quantity on-close]
  (r/with-let
   [bottles (r/atom "1") date (r/atom (formatting/today-iso)) notes (r/atom "")]
   [form-dialog
    {:open? true
     :title "Record Drink"
     :on-close on-close
     :save-label "Drink"
     :save-disabled? (str/blank? @date)
     :on-save (fn []
                (let [n (js/parseInt @bottles 10)]
                  (when (and (not (js/isNaN n)) (pos? n) (<= n quantity))
                    (api/adjust-wine-quantity
                     app-state
                     wine-id
                     (- n)
                     (assoc (drink-details @date @notes) :reason "drunk"))
                    (on-close))))} [day-field date]
    [bottles-field bottles quantity] [drink-notes-field notes]]))

(defn- gift-dialog
  [app-state wine-id on-close]
  (r/with-let
   [recipient (r/atom "") date (r/atom (formatting/today-iso))]
   [form-dialog
    {:open? true
     :title "Gift Bottle"
     :on-close on-close
     :save-label "Gift"
     :save-disabled? (str/blank? @date)
     :on-save (fn []
                (api/adjust-wine-quantity
                 app-state
                 wine-id
                 -1
                 {:reason "gift"
                  :occurred_at @date
                  :notes (when-not (str/blank? @recipient)
                           (str "Recipient: " (str/trim @recipient)))})
                (on-close))} [day-field date]
    [text-field
     {:value @recipient
      :label "Who is this for?"
      :fullWidth true
      :onChange (fn [e] (reset! recipient (.. e -target -value)))}]]))

(defn bottle-options
  "The bottle actions this wine's menu offers, on its card and its page alike.
   Some depend on its stock: finish the bottle while a Coravin one is open,
   take out while the cellar has sealed bottles, put back while any are out."
  [wine]
  (cond-> #{:drink :coravin-pour :gift}
    (:open_bottle_opened_at wine) (conj :finish-open)
    (pos? (common/cellar-count wine)) (conj :take-out)
    (pos? (common/out-count wine)) (conj :put-back)))

(defn- minus-menu
  [app-state {wine-id :id :as wine} anchor-el options open-dialog!]
  [menu
   {:anchorEl @anchor-el
    :open (boolean @anchor-el)
    :onClose #(reset! anchor-el nil)}
   (when (:drink options)
     [menu-item {:onClick (fn [] (reset! anchor-el nil) (open-dialog! :drink))}
      [list-item-icon [wine-bar {:fontSize "small" :color "primary"}]] "Drink"])
   (when (:coravin-pour options)
     [menu-item
      {:onClick (fn [] (reset! anchor-el nil) (open-dialog! :coravin-pour))}
      [list-item-icon [opacity {:fontSize "small" :color "primary"}]]
      "Coravin pour"])
   (when (:finish-open options)
     [menu-item
      {:onClick (fn [] (reset! anchor-el nil) (open-dialog! :finish-open))}
      [list-item-icon [opacity {:fontSize "small" :color "primary"}]]
      "Finish bottle (Coravin)"])
   (when (:take-out options)
     [menu-item
      {:onClick (fn []
                  (reset! anchor-el nil)
                  (if (< 1 (common/cellar-count wine))
                    (open-dialog! :take-out)
                    (api/take-out-of-cellar app-state wine-id 1)))}
      [list-item-icon [move-up {:fontSize "small" :color "primary"}]]
      "Take out of cellar"])
   (when (:put-back options)
     [menu-item
      {:onClick (fn []
                  (reset! anchor-el nil)
                  (put-back! app-state wine #(open-dialog! :put-back)))}
      [list-item-icon [inventory-icon {:fontSize "small" :color "primary"}]]
      "Back to cellar"])
   (when (:gift options)
     [menu-item {:onClick (fn [] (reset! anchor-el nil) (open-dialog! :gift))}
      "Gift"])
   (when (:broken options)
     [menu-item
      {:onClick
       (fn []
         (reset! anchor-el nil)
         (api/adjust-wine-quantity app-state wine-id -1 {:reason "broken"}))}
      "Broken"])
   (when (:correction options)
     [menu-item
      {:onClick (fn []
                  (reset! anchor-el nil)
                  (api/adjust-wine-quantity app-state
                                            wine-id
                                            -1
                                            {:reason "correction"}))}
      "Correction"])])

(defn bottle-menu
  "The menu of things to do with a bottle, and the dialog each opens."
  [_app-state _wine _anchor-el _options]
  (let [dialog (r/atom nil)
        close! #(reset! dialog nil)]
    (fn [app-state {wine-id :id :keys [quantity] :as wine} anchor-el options]
      [:<> [minus-menu app-state wine anchor-el options #(reset! dialog %)]
       (case @dialog
         :drink [drink-dialog app-state wine-id quantity close!]
         :coravin-pour [coravin-pour-dialog app-state wine-id close!]
         :finish-open [finish-bottle-dialog app-state wine-id close!]
         :take-out [take-out-dialog app-state wine-id (common/cellar-count wine)
                    close!]
         :put-back [put-back-dialog app-state wine-id (common/out-count wine)
                    close!]
         :gift [gift-dialog app-state wine-id close!]
         nil)])))

(defn- restock-dialog
  [app-state wine-id open? on-close]
  (r/with-let
   [quantity (r/atom "6") notes (r/atom "")]
   [form-dialog
    {:open? @open?
     :title "Restock Wine"
     :on-close on-close
     :save-label "Restock"
     :on-save (fn []
                (let [amount (js/parseInt @quantity 10)]
                  (when (and (not (js/isNaN amount)) (pos? amount))
                    (api/adjust-wine-quantity
                     app-state
                     wine-id
                     amount
                     {:reason "restock"
                      :notes (when-not (str/blank? @notes) @notes)})
                    (reset! notes "")
                    (on-close))))}
    [text-field
     {:value @quantity
      :type "number"
      :label "Number of bottles"
      :fullWidth true
      :autoFocus true
      :onChange (fn [e] (reset! quantity (.. e -target -value)))}]
    [text-field
     {:value @notes
      :label "Notes (optional)"
      :placeholder "e.g. Purchased from Vivino"
      :fullWidth true
      :multiline true
      :rows 3
      :onChange (fn [e] (reset! notes (.. e -target -value)))}]]))

(defn- plus-menu
  [app-state wine-id anchor-el on-restock]
  [menu
   {:anchorEl @anchor-el
    :open (boolean @anchor-el)
    :onClose #(reset! anchor-el nil)}
   [menu-item {:onClick (fn [] (reset! anchor-el nil) (on-restock))} "Restock"]
   [menu-item
    {:onClick
     (fn []
       (reset! anchor-el nil)
       (api/adjust-wine-quantity app-state wine-id 1 {:reason "return"}))}
    "Return to Cellar"]
   [menu-item
    {:onClick
     (fn []
       (reset! anchor-el nil)
       (api/adjust-wine-quantity app-state wine-id 1 {:reason "correction"}))}
    "Correction"]])

;; Quantity control component
(defn quantity-control
  "The bottle count with its menus. opts needs :wine; :mode :card leaves out
   the restocking side."
  [app-state wine-id quantity display-text original-quantity opts]
  (let [mode (:mode opts :detail) ;; :card or :detail
        show-plus? (not= mode :card)
        minus-options (cond-> (bottle-options (:wine opts))
                        (not= mode :card) (conj :broken :correction))
        minus-icon (:minus-icon opts [arrow-drop-down {:fontSize "small"}])]
    (r/with-let
     [anchor-el-add (r/atom nil) anchor-el-sub (r/atom nil) restock-open?
      (r/atom false)]
     [box {:display "flex" :alignItems "center"}
      [box
       {:component "span"
        :sx {:fontSize "1rem" :mx 1 :minWidth "1.5rem" :textAlign "center"}}
       display-text]
      [box {:display "flex" :flexDirection "column" :ml 0.5}
       ;; Increment Button
       (when show-plus?
         [button
          {:variant "text"
           :size "small"
           :sx {:minWidth 0 :p 0 :lineHeight 0.8}
           :disabled (and original-quantity (>= quantity original-quantity))
           :onClick
           (fn [e]
             (if (and original-quantity (>= quantity original-quantity))
               (js/alert
                (str "Cannot exceed original quantity (" original-quantity ")"))
               (reset! anchor-el-add (.-currentTarget e))))}
          [arrow-drop-up {:fontSize "small"}]])
       ;; Decrement Button
       [button
        {:variant "text"
         :size "small"
         :sx {:minWidth 0 :p 0 :lineHeight 0.8}
         :disabled (= quantity 0)
         :onClick (fn [e] (reset! anchor-el-sub (.-currentTarget e)))}
        minus-icon]
       (when show-plus?
         [plus-menu app-state wine-id anchor-el-add
          #(reset! restock-open? true)])
       [bottle-menu app-state (:wine opts) anchor-el-sub minus-options]
       (when @restock-open?
         [restock-dialog app-state wine-id restock-open?
          #(reset! restock-open? false)])]])))

(defn editable-field-wrapper
  "A generic wrapper for making any field editable.
   Options:
   - value: The current value of the field
   - on-save: Function to call when saving (receives new value)
   - on-cancel: Optional function to call when canceling edit mode
   - validate-fn: Optional validation function that returns error message or nil
   - empty-text: Text to display when value is empty - defaults to 'Not specified'
   - render-input-fn: Function that renders the input component (receives value, on-change, and error)
   - force-edit-mode?: If true, start in edit mode (useful for generated content)
   - compact?: If true, stack buttons vertically to save horizontal space"
  [{:keys [value on-save on-cancel validate-fn empty-text render-input-fn
           force-edit-mode? compact? display-sx format-fn inline?]
    :or {empty-text "Not specified" format-fn identity}}]
  (r/with-let
   [editing (r/atom (boolean force-edit-mode?)) field-value (r/atom value)
    field-error (r/atom nil) saving (r/atom false)]
   (if @editing
     ;; Edit mode
     [box {:display "flex" :flexDirection "column" :width "100%"}
      (if compact?
        ;; Compact mode: input on top, stacked buttons on the side
        [box {:display "flex" :alignItems "flex-start"}
         [box {:sx {:flex 1 :mr 1}}
          (render-input-fn @field-value
                           (fn [new-value]
                             (reset! field-value new-value)
                             (reset! field-error nil))
                           @field-error)]
         [box {:display "flex" :flexDirection "column" :gap 0.5}
          [icon-button
           {:color "primary"
            :size "small"
            :disabled (or (boolean @field-error) @saving)
            :onClick (fn []
                       (let [error (when validate-fn
                                     (validate-fn @field-value))]
                         (if error
                           (reset! field-error error)
                           (do (reset! saving true)
                               (-> (on-save (cond-> @field-value
                                              (string? @field-value) str/trim))
                                   (.then #(do (reset! saving false)
                                               (reset! editing false)))
                                   (.catch #(do (reset! saving false)
                                                (reset! field-error
                                                  "Save failed"))))))))}
           (if @saving [circular-progress {:size 20}] [save])]
          [icon-button
           {:color "secondary"
            :size "small"
            :disabled @saving
            :onClick (fn []
                       (reset! field-value value)
                       (reset! field-error nil)
                       (reset! editing false)
                       (when on-cancel (on-cancel)))} [cancel]]]]
        ;; Normal mode: horizontal layout
        [box {:display "flex" :alignItems "center"}
         [box {:sx {:flex 1 :mr 1}}
          (render-input-fn @field-value
                           (fn [new-value]
                             (reset! field-value new-value)
                             (reset! field-error nil))
                           @field-error)]
         [icon-button
          {:color "primary"
           :size "small"
           :disabled (or (boolean @field-error) @saving)
           :onClick (fn []
                      (let [error (when validate-fn (validate-fn @field-value))]
                        (if error
                          (reset! field-error error)
                          (do (reset! saving true)
                              (-> (on-save (cond-> @field-value
                                             (string? @field-value) str/trim))
                                  (.then #(do (reset! saving false)
                                              (reset! editing false)))
                                  (.catch #(do (reset! saving false)
                                               (reset! field-error
                                                 "Save failed"))))))))}
          (if @saving [circular-progress {:size 20}] [save])]
         [icon-button
          {:color "secondary"
           :size "small"
           :disabled @saving
           :onClick (fn []
                      (reset! field-value value)
                      (reset! field-error nil)
                      (reset! editing false)
                      (when on-cancel (on-cancel)))} [cancel]]])]
     ;; View mode
     [box
      (cond-> {:display (if inline? "inline-flex" "flex")
               :alignItems "center"
               :sx {:cursor "pointer"
                    :borderRadius 1
                    :px 0.5
                    :mx -0.5
                    "&:hover" {:bgcolor "action.hover"}}
               :onClick #(do (reset! field-value value)
                             (reset! field-error nil)
                             (reset! editing true))}
        (not inline?) (assoc :width "100%"))
      (let [empty? (or (nil? value) (str/blank? (str value)))]
        [typography
         {:variant "body1"
          :sx (merge (or display-sx {})
                     (when empty?
                       {:color "text.disabled" :fontStyle "italic"}))}
         (if empty? empty-text (format-fn value))])])))

  ;; Specific field implementations
(defn editable-text-field
  "Standard text field implementation of editable-field"
  [{:keys [text-field-props] :as props}]
  [editable-field-wrapper
   (assoc props
          :render-input-fn
          (fn [value on-change error]
            [text-field
             (merge {:value value
                     :size "small"
                     :fullWidth true
                     :autoFocus true
                     :error (boolean error)
                     :helperText error
                     :onChange (fn [e] (on-change (.. e -target -value)))
                     :InputProps (when (seq (str value))
                                   {:endAdornment
                                    (r/as-element
                                     [input-adornment {:position "end"}
                                      [icon-button
                                       {:size "small"
                                        :edge "end"
                                        :on-click #(on-change "")
                                        :sx {:color "text.secondary"}}
                                       [close {:fontSize "small"}]]])})}
                    text-field-props)]))])

(defn editable-autocomplete-field
  "Autocomplete implementation of editable-field"
  [{:keys [options option-label free-solo multiple tooltip] :as props}]
  [editable-field-wrapper
   (assoc
    props
    :render-input-fn
    (fn [value on-change error]
      [autocomplete
       {:multiple (boolean multiple)
        :freeSolo (boolean free-solo)
        :options options
        :size "small"
        :sx {"& .MuiAutocomplete-clearIndicator" {:color "text.secondary"}
             "& .MuiAutocomplete-popupIndicator" {:color "text.secondary"}}
        :value (cond-> value multiple (or []))
        :getOptionLabel (or option-label
                            (fn [option]
                              (cond (nil? option) ""
                                    (string? option) option
                                    :else (str option))))
        :renderInput (fn [params]
                       (let [text-field-el [text-field
                                            (merge (safe-js-props params)
                                                   {:variant "outlined"
                                                    :size "small"
                                                    :error (boolean error)
                                                    :helperText error
                                                    :autoFocus true})]]
                         (r/as-element
                          (if tooltip
                            [mui-tooltip/tooltip
                             {:title tooltip :arrow true :placement "top"}
                             [box {:sx {:width "100%"}} text-field-el]]
                            text-field-el))))
        :onChange (fn [_event new-value] (on-change new-value))
        :on-input-change (when (and free-solo (not multiple))
                           (fn [_event new-value reason]
                             (when (= reason "input") (on-change new-value))))
        :clearOnBlur true
        :autoHighlight true
        :selectOnFocus true
        :disableCloseOnSelect multiple
        :blur-on-select "touch"
        :openOnFocus true
        :forcePopupIcon false}]))])

(defn editable-classification-field
  "Classification field implementation of editable-field for country, region, Appellation, and classification"
  [{:keys [field-type wine classifications] :as props}]
  (let [country (:country wine)
        region (:region wine)
        appellation (:appellation wine)
        classification (:classification wine)
        raw-options
        (case field-type
          :country (formatting/unique-countries classifications)
          :region (formatting/regions-for-country classifications country)
          :appellation
          (formatting/appellations-for-region classifications country region)
          :vineyard
          (formatting/vineyards-for-region classifications country region)
          :classification (formatting/classifications-for-appellation
                           classifications
                           country
                           region
                           appellation)
          :designation (formatting/designations-for-classification
                        classifications
                        country
                        region
                        appellation
                        classification)
          [])
        options (into [] (map str) (or raw-options []))]
    [editable-autocomplete-field
     (assoc props
            :options options
            :free-solo true
            :value (if (nil? (:value props)) "" (:value props)))]))
  ;; Utility functions
(defn search-text-field
  "Search input bound to a ratom, with a clear button when non-empty."
  [{:keys [search-atom label sx]}]
  [text-field
   (cond-> {:label label
            :value @search-atom
            :on-change #(reset! search-atom (-> %
                                                .-target
                                                .-value))
            :size "small"
            :full-width true
            :sx (or sx {:mb 2})}
     (seq @search-atom)
     (assoc :InputProps
            {:endAdornment (r/as-element [input-adornment {:position "end"}
                                          [icon-button
                                           {:size "small"
                                            :edge "end"
                                            :on-click #(reset! search-atom "")
                                            :sx {:color "text.secondary"}}
                                           [close {:fontSize "small"}]]])}))])

(defn format-label
  "Convert a keyword like :producer or :wine-type to a human-readable label"
  [k]
  (-> (name k)
      (str/replace #"-|_" " ")
      (str/capitalize)))

(defn toggle-button
  "A button that toggles a boolean value in app-state"
  [{:keys [app-state path show-text hide-text color variant on-click]
    :or
    {color "primary" variant "contained" show-text "Show" hide-text "Hide"}}]
  [box {:sx {:mb 2}}
   [button
    {:variant variant
     :color color
     :onClick (or on-click #(swap! app-state update-in path not))}
    (if @(r/cursor app-state path) hide-text show-text)]])
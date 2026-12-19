(ns wine-cellar.views.wines.varieties
  (:require [clojure.string :as str]
            [reagent.core :as r]
            [reagent-mui.material.box :refer [box]]
            [reagent-mui.material.button :refer [button]]
            [reagent-mui.material.dialog :refer [dialog]]
            [reagent-mui.material.dialog-actions :refer [dialog-actions]]
            [reagent-mui.material.dialog-content :refer [dialog-content]]
            [reagent-mui.material.dialog-title :refer [dialog-title]]
            [reagent-mui.material.icon-button :refer [icon-button]]
            [wine-cellar.views.components.text-field :refer [text-field]]
            [reagent-mui.material.typography :refer [typography]]
            [reagent-mui.material.tooltip :refer [tooltip]]
            [reagent-mui.icons.add :refer [add]]
            [reagent-mui.icons.close :refer [close]]
            [wine-cellar.api :as api]
            [wine-cellar.views.components.confirm :refer [confirm!]]
            [wine-cellar.views.components.form :refer
             [form-container form-actions form-row select-field number-field]]))

(defn grape-variety->option [gv] {"id" (:id gv) "label" (:name gv)})

(defn get-variety-data
  [app-state]
  (let [editing-id @(r/cursor app-state [:editing-wine-variety-id])]
    {:editing-id editing-id
     :variety (if editing-id
                @(r/cursor app-state [:editing-wine-variety])
                @(r/cursor app-state [:new-wine-variety]))
     :grape-varieties @(r/cursor app-state [:grape-varieties])
     :current-varieties @(r/cursor app-state [:wine-varieties])
     :submitting? @(r/cursor app-state [:submitting-wine-variety?])}))

(defn get-available-varieties
  [{:keys [editing-id grape-varieties current-varieties]}]
  (let [added-variety-ids (set (map :variety_id current-varieties))]
    (if editing-id
      grape-varieties
      (filter #(not (contains? added-variety-ids (:id %))) grape-varieties))))

(defn create-submit-handler
  [app-state wine-id
   {:keys [editing-id]
    {:keys [variety_id variety_name percentage] :as variety} :variety}]
  (fn []
    (cond
      ;; Case 1: Editing an existing variety (only percentage can be
      ;; changed)
      editing-id (do (swap! app-state assoc :submitting-wine-variety? true)
                     (api/update-wine-variety-percentage app-state
                                                         wine-id
                                                         editing-id
                                                         percentage))
      ;; Case 2: Selected an existing variety from dropdown
      variety_id (do (swap! app-state assoc :submitting-wine-variety? true)
                     (api/add-variety-to-wine app-state wine-id variety))
      ;; Case 3: Entered a new variety name (free-solo)
      variety_name (do (swap! app-state assoc :submitting-wine-variety? true)
                       (-> (api/create-grape-variety app-state variety)
                           (.then (fn [{:keys [id]}]
                                    (api/add-variety-to-wine
                                     app-state
                                     wine-id
                                     (assoc variety :variety_id id))))))
      ;; Case 4: No variety selected or entered
      :else (swap! app-state assoc :error "Grape variety is required"))))

(defn variety-selector
  [app-state variety-data]
  (let [{:keys [editing-id variety grape-varieties]} variety-data
        available-varieties (get-available-varieties variety-data)]
    (if editing-id
      [typography {:variant "h6"} (:variety_name variety)]
      (letfn [(update-new-variety! [f]
                (swap! app-state update :new-wine-variety (fnil f {})))
              (set-free-solo-name! [text]
                (update-new-variety!
                 (fn [variety]
                   (let [trimmed (str/trim (or text ""))]
                     (-> variety
                         (dissoc :variety_id)
                         ((if (str/blank? trimmed)
                            #(dissoc % :variety_name)
                            #(assoc % :variety_name trimmed))))))))]
        (let [selected-option
              (when-let [gv (first (filter #(= (:id %) (:variety_id variety))
                                           grape-varieties))]
                (clj->js (grape-variety->option gv)))]
          [select-field
           {:label "Grape Variety"
            :required true
            :free-solo true
            :value (or @(r/cursor app-state [:new-wine-variety :variety_name])
                       selected-option)
            :input-value @(r/cursor app-state [:new-wine-variety :variety_name])
            :options (clj->js (mapv grape-variety->option available-varieties))
            :on-input-change (fn [value reason]
                               (case reason
                                 "input" (set-free-solo-name! value)
                                 "clear" (update-new-variety!
                                          #(-> %
                                               (dissoc :variety_name)
                                               (dissoc :variety_id)))
                                 nil))
            :on-change (fn [value]
                         (if (string? value)
                           (set-free-solo-name! value)
                           (update-new-variety!
                            (fn [variety]
                              (-> variety
                                  (assoc :variety_id (when value (.-id value)))
                                  (dissoc :variety_name))))))
            :helper-text "Select an existing variety or type a new one"}])))))

(defn percentage-field
  [app-state {:keys [editing-id variety]}]
  [number-field
   {:label "Percentage"
    :required false
    :min 0
    :max 100
    :value (:percentage variety)
    :helper-text "Percentage of this grape in the wine blend (0-100)"
    :on-change #(swap! app-state assoc-in
                  [(if editing-id :editing-wine-variety :new-wine-variety)
                   :percentage]
                  (when-not (empty? %) (js/parseInt % 10)))}])

(defn form-cancel-handler
  [app-state]
  #(swap! app-state assoc
     :show-wine-variety-form? false
     :editing-wine-variety-id nil
     :new-wine-variety {}))

(defn wine-variety-form
  [app-state wine-id]
  (let [variety-data (get-variety-data app-state)
        {:keys [editing-id submitting?]} variety-data
        submit-handler (create-submit-handler app-state wine-id variety-data)]
    [form-container
     {:title (if editing-id "Edit Grape Variety" "Add Grape Variety")
      :on-submit submit-handler}
     [form-row [variety-selector app-state variety-data]]
     [form-row [percentage-field app-state variety-data]]
     [form-actions
      {:submit-text (if editing-id "Update" "Add")
       :cancel-text "Cancel"
       :loading? submitting?
       :on-cancel (form-cancel-handler app-state)}]]))

(defn- variety-edit-modal
  [app-state wine-id variety open-variety]
  (r/with-let
   [pct-val (r/atom (when-let [p (:percentage variety)] (str p)))]
   [dialog
    {:open true
     :onClose #(reset! open-variety nil)
     :maxWidth "xs"
     :fullWidth true} [dialog-title (:variety_name variety)]
    [dialog-content
     [box {:sx {:pt 1}}
      [text-field
       {:value (or @pct-val "")
        :label "Percentage"
        :type "number"
        :fullWidth true
        :size "small"
        :inputProps {:min 0 :max 100}
        :helperText "Percentage of this grape in the blend (0–100)"
        :onChange (fn [e] (reset! pct-val (.. e -target -value)))}]]]
    [dialog-actions
     [button
      {:color "error"
       :sx {:mr "auto"}
       :onClick (fn []
                  (reset! open-variety nil)
                  (confirm! app-state
                            {:title (str "Remove " (:variety_name variety) "?")
                             :message "The grape comes off this wine's blend."
                             :confirm-label "Remove"
                             :danger? true
                             :on-confirm #(api/remove-variety-from-wine
                                           app-state
                                           wine-id
                                           (:variety_id variety))}))} "Delete"]
     [button {:onClick #(reset! open-variety nil)} "Cancel"]
     [button
      {:variant "contained"
       :onClick (fn []
                  (let [pct (when-not (str/blank? @pct-val)
                              (js/parseInt @pct-val 10))]
                    (api/update-wine-variety-percentage app-state
                                                        wine-id
                                                        (:variety_id variety)
                                                        pct)
                    (reset! open-variety nil)))} "Save"]]]))

(defn wine-varieties-list
  [app-state wine-id]
  (r/with-let
   [open-variety (r/atom nil)]
   (let [varieties @(r/cursor app-state [:wine-varieties])
         variety-total
         (when-let [percentages (seq (remove nil? (map :percentage varieties)))]
           (reduce + percentages))]
     [box {:sx {:width "100%"}}
      (if (empty? varieties)
        [typography {:variant "body1"}
         "No grape varieties associated with this wine."]
        [box
         (for [variety (sort-by (fn [v] [(if (:percentage v) 0 1)
                                         (- (or (:percentage v) 0))])
                                varieties)]
           ^{:key (:variety_id variety)}
           [box
            {:sx {:display "flex"
                  :alignItems "center"
                  :cursor "pointer"
                  :py 0.75
                  :px 0.5
                  :mx -0.5
                  :borderRadius 1
                  "&:hover" {:bgcolor "action.hover"}}
             :onClick #(reset! open-variety variety)}
            [typography {:sx {:flex 1} :variant "body1"}
             (:variety_name variety)]
            [typography {:variant "body2" :color "text.secondary"}
             (if (:percentage variety) (str (:percentage variety) "%") "–")]])])
      (when (and variety-total (not= variety-total 100))
        [typography {:variant "body1"} (str "Total: " variety-total "%")])
      (when-not @(r/cursor app-state [:show-wine-variety-form?])
        [tooltip {:title "Add grape variety" :placement "right" :arrow true}
         [button
          {:size "small"
           :sx {:mt 1 :color "text.secondary" :minWidth 0 :p 0.5}
           :on-click #(swap! app-state assoc :show-wine-variety-form? true)}
          [add {:fontSize "small"}]]])
      (when @(r/cursor app-state [:show-wine-variety-form?])
        [wine-variety-form app-state wine-id])
      (when @open-variety
        [variety-edit-modal app-state wine-id @open-variety open-variety])])))

(defn- same-variety?
  [a b]
  (= (str/lower-case (str/trim a)) (str/lower-case (str/trim b))))

(defn label-varieties->new-wine
  "Label analysis names grapes as {:name :percentage}; the new wine keeps
  them as {:variety_name :percentage}, the shape the create endpoint takes."
  [varieties]
  (vec (for [{:keys [name percentage]} varieties
             :when (not (str/blank? name))]
         {:variety_name (str/trim name) :percentage percentage})))

(defn new-wine-varieties
  "Grapes for a wine not yet saved: they ride along in [:new-wine :varieties]
  and are created with the wine."
  [app-state]
  (let [path [:new-wine :varieties]
        varieties @(r/cursor app-state path)
        ;; checks the list current at the time of adding, not this
        ;; render's: Enter adds the grape and the field's blur then offers
        ;; it again
        add! (fn [variety-name]
               (let [trimmed (str/trim (or variety-name ""))]
                 (when-not (str/blank? trimmed)
                   (swap! app-state update-in
                     path
                     (fn [vs]
                       (cond-> (vec vs)
                         (not-any? #(same-variety? trimmed (:variety_name %))
                                   vs)
                         (conj {:variety_name trimmed})))))))
        options (->> @(r/cursor app-state [:grape-varieties])
                     (map :name)
                     (remove (fn [n]
                               (some #(same-variety? n (:variety_name %))
                                     varieties))))]
    [box {:sx {:width "100%"}}
     (for [[idx {:keys [variety_name percentage]}] (map-indexed vector
                                                                varieties)]
       ^{:key (str idx "-" variety_name)}
       [box {:sx {:display "flex" :alignItems "center" :gap 1}}
        [typography {:sx {:flex 1} :variant "body1"} variety_name]
        [box {:sx {:width 110}}
         [number-field
          {:label "%"
           :min 0
           :max 100
           :value (or percentage "")
           :on-change #(swap! app-state assoc-in
                         (conj path idx :percentage)
                         (when-not (str/blank? %) (js/parseFloat %)))}]]
        [icon-button
         {:size "small"
          :aria-label (str "Remove " variety_name)
          :on-click #(swap! app-state update-in
                       path
                       (fn [vs]
                         (into (subvec vs 0 idx) (subvec vs (inc idx)))))}
         [close {:fontSize "small"}]]])
     ;; keyed on the count so the field clears once a grape is added
     ^{:key (str "add-variety-" (count varieties))}
     [select-field
      {:label "Add a grape"
       :free-solo true
       :value nil
       :options (clj->js options)
       :helper-text "Analyze Label fills these in when the label names them"
       :on-change #(when (string? %) (add! %))}]]))

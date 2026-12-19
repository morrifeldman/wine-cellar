(ns wine-cellar.views.tasting-notes.form
  (:require [reagent.core :as r]
            [reagent-mui.material.grid :refer [grid]]
            [wine-cellar.api :as api]
            [wine-cellar.utils.formatting :refer [format-date-iso today-iso]]
            [wine-cellar.common :as common]
            [wine-cellar.views.components.form :refer
             [bound-text-field checkbox-field date-field form-actions
              form-container form-row number-field select-field]]
            [reagent-mui.material.divider :refer [divider]]
            [wine-cellar.views.components.wset-shared :as wset-shared]
            [wine-cellar.views.components.wset-appearance :refer
             [wset-appearance-section]]
            [wine-cellar.views.components.wset-nose :refer [wset-nose-section]]
            [wine-cellar.views.components.wset-palate :refer
             [wset-palate-section]]
            [wine-cellar.views.components.wset-conclusions :refer
             [wset-conclusions-section]]))

(defn- remember-baseline!
  "Snapshot the form as it opens, so leaving a note you never touched doesn't
   ask you to discard anything."
  [app-state]
  (swap! app-state #(assoc % :tasting-note-baseline (:new-tasting-note %))))

(defn- initialize-editing-note!
  [app-state editing-note wine-id editing-note-id]
  (swap! app-state assoc
    :new-tasting-note
    (-> editing-note
        (assoc :note-id editing-note-id)
        (assoc :wine-id wine-id)
        (update :notes #(or % ""))))
  (remember-baseline! app-state))

(defn- initialize-new-note!
  [app-state wine-id]
  (swap! app-state update
    :new-tasting-note
    #(-> %
         (assoc :wine-id wine-id)
         (update :tasting_date (fn [d] (or d (today-iso))))
         (update :notes (fn [n] (or n "")))))
  (remember-baseline! app-state))

(defn- note-without-text
  "The note being edited, minus its free text. The form renders from this so
   that typing in a text box re-renders only that box."
  [app-state]
  (-> @(r/cursor app-state [:new-tasting-note])
      (dissoc :notes)
      (update :wset_data wset-shared/without-text)))

(defn- get-form-state
  [app-state]
  (let [editing-note-id @(r/cursor app-state [:editing-note-id])
        editing? (boolean editing-note-id)
        editing-note (when editing?
                       (first (filter #(= (:id %) editing-note-id)
                                      @(r/cursor app-state [:tasting-notes]))))]
    {:editing-note-id editing-note-id
     :editing? editing?
     :editing-note editing-note
     :submitting? @(r/cursor app-state [:submitting-note?])}))

(defn- handle-form-initialization!
  [app-state wine-id last-wine-id last-note-id
   {:keys [editing? editing-note editing-note-id]}]
  (when (and editing? (not= @last-note-id editing-note-id))
    (reset! last-note-id editing-note-id)
    (initialize-editing-note! app-state editing-note wine-id editing-note-id))
  (when (and (not editing?) (not= @last-wine-id wine-id))
    (reset! last-wine-id wine-id)
    (initialize-new-note! app-state wine-id)))

(defn- notes-field
  [app-state wset-mode?]
  [bound-text-field app-state [:new-tasting-note :notes]
   {:multiline true
    :rows 12
    :required (not wset-mode?)
    :sx {"& .MuiOutlinedInput-root" {:border "none" :borderRadius 2}}
    :placeholder (if wset-mode?
                   "Enter your tasting notes here... (Optional)"
                   "Enter your tasting notes here...")}])

(defn- collect-note-data
  [note]
  (-> note
      (update :rating (fn [r] (if (string? r) (js/parseInt r) r)))
      (dissoc :wine-id :note-id)))

(defn- wset-sections
  [app-state updated-note style-info]
  (let [section (fn [k] (get-in updated-note [:wset_data k] {}))
        path (fn [k] [:new-tasting-note :wset_data k])]
    [form-row
     [grid {:container true :spacing 2}
      [grid {:item true :xs 12}
       [wset-appearance-section
        {:appearance (section :appearance)
         :style-info style-info
         :state app-state
         :path (path :appearance)}]]
      [grid {:item true :xs 12}
       [wset-nose-section
        {:nose (section :nose) :state app-state :path (path :nose)}]]
      [grid {:item true :xs 12}
       [wset-palate-section
        {:palate (section :palate)
         :style-info style-info
         :nose (section :nose)
         :state app-state
         :path (path :palate)}]]
      [grid {:item true :xs 12}
       [wset-conclusions-section
        {:conclusions (section :conclusions)
         :state app-state
         :path (path :conclusions)}]]]]))

;; TODO -- add type for external tasting notes
(defn tasting-note-form
  [app-state wine-id & [on-close]]
  (r/with-let
   [last-wine-id (r/atom nil) last-note-id (r/atom nil) wset-expanded?
    (r/atom false)]
   (let [form-state (get-form-state app-state)]
     (handle-form-initialization! app-state
                                  wine-id
                                  last-wine-id
                                  last-note-id
                                  form-state)
     (let [{:keys [editing? editing-note-id editing-note submitting?]}
           form-state
           updated-note @(r/track note-without-text app-state)
           current-wine (first (filter #(= (:id %) wine-id)
                                       @(r/cursor app-state [:wines])))
           style-info (common/style->info (get current-wine :style "Red"))
           wset-style (:wset-style style-info)
           is-external (boolean (:is_external updated-note))
           wset-mode? (boolean (get-in updated-note [:wset_data :note_type]))
           show-notes? (or (not wset-mode?) (seq (:notes editing-note)))]
       [form-container
        {:title (if editing? "Edit Tasting Note" "Add Tasting Note")
         :on-submit
         ;; the whole note, text included — updated-note leaves the text
         ;; out
         #(let [note-data (collect-note-data (:new-tasting-note @app-state))]
            (swap! app-state assoc :submitting-note? true)
            (if editing?
              (do (api/update-tasting-note app-state
                                           wine-id
                                           editing-note-id
                                           note-data)
                  (when on-close (on-close)))
              (do (api/create-tasting-note app-state wine-id note-data)
                  (when on-close (on-close)))))}
        [form-row
         [checkbox-field
          {:label "External Tasting Note"
           :checked is-external
           :on-change
           #(swap! app-state update-in [:new-tasting-note :is_external] not)}]]
        (when is-external
          [form-row
           [select-field
            {:label "Source"
             :required true
             :value (:source updated-note)
             :options (or @(r/cursor app-state [:tasting-note-sources]) [])
             :free-solo true
             :helper-text "Choose from existing sources or type a new one"
             ;; no :on-input-change — free-solo text commits on
             ;; blur/selection so typing doesn't write to app-state per
             ;; keystroke
             :on-change
             #(swap! app-state assoc-in [:new-tasting-note :source] %)}]])
        [form-row
         [checkbox-field
          {:label "WSET Structured Tasting"
           :checked wset-mode?
           :on-change
           #(if wset-mode?
              (do (swap! app-state assoc-in [:new-tasting-note :wset_data] nil)
                  (reset! wset-expanded? false))
              (do (swap! app-state assoc-in
                    [:new-tasting-note :wset_data]
                    {:note_type "wset_level_3"
                     :version "1.0"
                     :wset_wine_style wset-style
                     :appearance
                     {:colour (or (:default-color style-info) :garnet)
                      :intensity (or (:default-intensity style-info) :medium)}
                     :nose {}
                     :palate {}
                     :conclusions {}})
                  (reset! wset-expanded? true)))}]]
        (when wset-mode? [wset-sections app-state updated-note style-info])
        (when (and wset-mode? @wset-expanded?)
          [form-row [divider {:sx {:my 2 :borderColor "rating.medium"}}]])
        [form-row
         [date-field
          {:label "Tasting Date"
           :required (and (not is-external)
                          (not (and editing?
                                    (nil? (:tasting_date editing-note)))))
           :value (format-date-iso (:tasting_date updated-note))
           :helper-text (cond is-external "Optional for external notes"
                              (and editing? (nil? (:tasting_date editing-note)))
                              "Optional when editing existing dateless notes"
                              :else nil)
           :on-change
           #(swap! app-state assoc-in [:new-tasting-note :tasting_date] %)}]]
        (when show-notes?
          [grid {:item true :xs 12} [notes-field app-state wset-mode?]])
        [form-row
         [number-field
          {:label "Rating (1-100)"
           :required false
           :min (first common/rating-range)
           :max (second common/rating-range)
           :value (:rating updated-note)
           :on-change #(swap! app-state assoc-in
                         [:new-tasting-note :rating]
                         (js/parseInt %))}]]
        [form-actions
         {:submit-text (if editing? "Update Note" "Add Note")
          :loading? submitting?
          :cancel-text "Cancel"
          :on-delete
          (when editing?
            (fn []
              (api/delete-tasting-note app-state wine-id editing-note-id)
              (swap! app-state assoc
                :editing-note-id nil
                :new-tasting-note {}
                :tasting-note-baseline nil)
              (when on-close (on-close))))
          :on-cancel #(when on-close (on-close))}]]))))

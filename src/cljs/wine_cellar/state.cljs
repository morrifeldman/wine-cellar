(ns wine-cellar.state
  (:require [reagent.core :as r]
            [wine-cellar.nav :as nav]))

(defn slice
  "The top-level keys ks of app-state, as a map, read through one cursor per
   key. A view that calls this during render re-renders when one of those
   values changes, rather than on every change to app-state the way
   `@app-state` would."
  [app-state ks]
  (into {} (map (fn [k] [k @(r/cursor app-state [k])])) ks))

(def default-recipe-filters
  "Recipe-tab filter selections. They live in app-state so a trip to another
   bar tab and back (a recipe ingredient link, then Back) comes home to the
   same filtered list."
  {:search ""
   :tags #{}
   :spirits #{}
   :subspirits #{}
   :ingredients #{}
   :include-garnishes? false
   :show-ingredient-filter? false
   :open-ingredient-cat nil
   :makeable nil})

(def default-sort
  "The wine list's sort on load and after a filter reset: the wines touched most
   recently first."
  {:field :last_activity_at :direction :desc})

(def initial-app-state
  "Initial app state structure - shared between initialization and reset"
  {:wines []
   :classifications []
   :new-wine {:bottle_format "Standard (750ml)"}
   :error nil
   :loading? false
   :selected-wine-id nil
   :selected-wine-ids #{}
   :show-out-of-stock? false
   :show-selected-wines? false
   :show-wine-form? false
   :show-stats? false
   :stats-metric :bottles
   :stats-window-group :overall
   :show-filters? false
   :show-debug-controls? false
   :tasting-notes []
   :new-tasting-note {}
   :sort default-sort
   :filters
   {:search "" :country nil :region nil :styles [] :style nil :varieties []}
   :view nil
   :verbose-logging
   {:enabled? false :loading? false :updating? false :error nil}
   :ai {:provider nil ; Will be set from backend default
        :effort nil ; Claude only; also set from backend default
        :models nil}
   :chat {:open? false
          :messages []
          :conversations []
          :active-conversation nil
          :active-conversation-id nil
          :conversation-loading? false
          :conversations-loaded? false
          :messages-loading? false
          :creating-conversation? false
          :pinning-conversation-id nil
          :renaming-conversation-id nil
          :deleting-conversation-id nil
          :sidebar-open? false
          :scope nil
          :error nil}
   :sensor-readings {:latest []
                     :series []
                     :loading-latest? false
                     :loading-series? false
                     :bucket "1d"
                     :range :30d
                     :device-id nil
                     :error nil}
   :blind-tastings {:list []
                    :loading? false
                    :error nil
                    :form {}
                    :show-form? false
                    :show-link-dialog? false
                    :linking-note-id nil
                    :submitting? false}
   :bar {:spirits []
         :inventory-items []
         :recipes []
         :loading? false
         :error nil
         :active-tab :recipes
         :show-spirit-form? false
         :editing-spirit-id nil
         :show-recipe-form? false
         :editing-recipe-id nil
         :new-spirit {}
         :new-recipe {:ingredients []}
         :recipe-filters default-recipe-filters}})

(defn toggle-wine-selection!
  "Add or remove a wine id from the multi-select set. The URL holds the set, so
   the checkbox changes the URL and reads its own state back from it."
  [app-state wine-id checked?]
  (let [ids (or (:selected-wine-ids @app-state) #{})]
    (nav/set-selected-wines!
     (if checked? (conj ids wine-id) (disj ids wine-id)))))

(defn clear-selected-wines!
  "Remove all manually selected wines and exit selected-only view."
  [_app-state]
  (nav/set-selected-wines! #{}))

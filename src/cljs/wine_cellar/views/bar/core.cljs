(ns wine-cellar.views.bar.core
  (:require [reagent.core :as r]
            [reagent-mui.material.box :refer [box]]
            [reagent-mui.material.tabs :refer [tabs]]
            [reagent-mui.material.tab :refer [tab]]
            [reagent-mui.material.button :refer [button]]
            [reagent-mui.icons.add :refer [add]]
            [reagent-mui.icons.arrow-back :refer [arrow-back]]
            [reagent-mui.icons.camera-alt :refer [camera-alt]]
            [wine-cellar.nav :as nav]
            [wine-cellar.state :as state]
            [wine-cellar.views.bar.spirits :refer [spirits-tab]]
            [wine-cellar.views.bar.inventory :refer [inventory-tab]]
            [wine-cellar.views.bar.photo-import :refer [photo-import-dialog]]
            [wine-cellar.views.bar.recipes :refer
             [recipes-tab save-recipe-dialog]]))

(def tab-values {:recipes 0 :spirits 1 :inventory 2})

(def tab-keys (into {} (map (fn [[k v]] [v k]) tab-values)))

(def add-form-key
  {:spirits :show-spirit-form?
   :recipes :show-recipe-form?
   :inventory :show-inventory-form?})

(defn bar-page
  [app-state]
  (let [active-tab (or @(r/cursor app-state [:bar :active-tab]) :recipes)
        tab-index (get tab-values active-tab 0)]
    [box
     [box
      {:sx {:display "flex"
            :alignItems "center"
            :mb 2
            :borderBottom "1px solid rgba(0,0,0,0.12)"}}
      [button
       {:size "small"
        :title "Wine Cellar"
        :sx {:color "text.secondary" :minWidth 0 :p 0.5 :mr 1}
        :on-click #(nav/go-wines!)} [arrow-back {:fontSize "small"}]]
      [tabs
       {:value tab-index
        :on-change (fn [_ v]
                     ;; A hand-picked tab starts fresh: drop the add-form
                     ;; prefill a recipe ingredient left for the
                     ;; Ingredients tab, and clear the recipe filters that
                     ;; only a Back should keep. The highlights clear
                     ;; themselves — the tab's URL doesn't name any.
                     (swap! app-state update
                       :bar
                       (fn [bar]
                         (-> bar
                             (dissoc :new-inventory-item)
                             (assoc :recipe-filters
                                    state/default-recipe-filters))))
                     (case (get tab-keys v :recipes)
                       :spirits (nav/go-bar-spirits!)
                       :inventory (nav/go-bar-inventory!)
                       (nav/go-bar-recipes!)))
        ;; MUI's own tab widths push the last label off a narrow phone, so
        ;; there the tabs shrink to their text and share what's left over.
        :sx {:flex 1
             "& .MuiTab-root" {:minWidth {:xs 0 :sm 90}
                               :px {:xs 1 :sm 2}
                               :flexGrow {:xs 1 :sm 0}}}}
       [tab {:label "Recipes"}] [tab {:label "Spirits"}]
       [tab {:label "Ingredients"}]]
      (when (= active-tab :recipes)
        [button
         {:size "small"
          :title "Import recipe from photo"
          :data-testid "import-recipe-photo"
          :sx {:color "text.secondary" :minWidth 0 :p 0.5 :ml 1}
          :on-click
          #(swap! app-state assoc-in [:bar :photo-import :open?] true)}
         [camera-alt {:fontSize "small"}]])
      [button
       {:size "small"
        :sx {:color "text.secondary" :minWidth 0 :p 0.5 :ml 1}
        :on-click
        #(swap! app-state assoc-in [:bar (get add-form-key active-tab)] true)}
       [add {:fontSize "small"}]]]
     (case active-tab
       :spirits [spirits-tab app-state]
       :recipes [recipes-tab app-state]
       :inventory [inventory-tab app-state]
       [recipes-tab app-state]) [save-recipe-dialog app-state]
     [photo-import-dialog app-state]]))

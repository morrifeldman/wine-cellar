(ns wine-cellar.views.components.wset-conclusions
  (:require [reagent.core :as r]
            [reagent-mui.material.grid :refer [grid]]
            [reagent-mui.material.typography :refer [typography]]
            [reagent-mui.material.collapse :refer [collapse]]
            [reagent-mui.material.icon-button :refer [icon-button]]
            [reagent-mui.icons.expand-more :refer [expand-more]]
            [wine-cellar.common :refer [wset-lexicon]]
            [wine-cellar.views.components.wset-shared :refer
             [radio-group-field]]
            [wine-cellar.views.components.form :refer [bound-text-field]]))

(defn wset-conclusions-section
  "WSET Level 3 Conclusions Assessment Component. Edits go to path in state; pass the
   section without its free text (wset-shared/without-text)"
  [{:keys [conclusions state path]}]
  (r/with-let
   [expanded? (r/atom false)]
   (let [;; merge: the section map comes without its free text, which
         ;; must survive edits to the other fields
         on-change #(swap! state update-in path merge %)
         update-field (fn [field value]
                        (on-change (assoc conclusions field value)))]
     [grid {:container true :spacing 2}
      ;; Section Header with collapse toggle
      [grid {:item true :xs 12}
       [grid {:container true :alignItems "center" :spacing 1}
        [grid {:item true :xs true}
         [typography {:variant "h6" :gutterBottom false} "CONCLUSIONS"]]
        [grid {:item true :xs "auto"}
         [icon-button
          {:size "small"
           :onClick #(swap! expanded? not)
           :sx {:transform (if @expanded? "rotate(180deg)" "rotate(0deg)")
                :transition "transform 0.2s ease-in-out"
                :color "text.primary"}}
          [expand-more {:sx {:color "text.primary"}}]]]]]
      ;; Collapsible content
      [grid {:item true :xs 12}
       [collapse {:in @expanded?}
        [grid {:container true :spacing 2 :sx {:pt 1}}
         ;; Quality Level
         [radio-group-field
          {:label "Quality Level"
           :value (:quality-level conclusions)
           :options (get-in wset-lexicon [:enums :quality-level])
           :on-change #(update-field :quality-level %)}]
         ;; Readiness for Drinking
         [radio-group-field
          {:label "Readiness for Drinking"
           :value (:readiness conclusions)
           :options (get-in wset-lexicon [:enums :readiness])
           :on-change #(update-field :readiness %)}]
         ;; Final Comments
         [grid {:item true :xs 12}
          [bound-text-field state (conj path :final_comments)
           {:label "Final Comments"
            :multiline true
            :rows 4
            :helper-text
            "Overall assessment, drinking window, food pairing suggestions, etc."}]]]]]])))
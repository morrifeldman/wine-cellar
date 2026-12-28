(ns wine-cellar.views.components.wine-card
  (:require [clojure.string :as str]
            [goog.string :as gstring]
            [goog.string.format]
            [reagent.core :as r]
            [reagent-mui.material.box :refer [box]]
            [reagent-mui.material.typography :refer [typography]]
            [reagent-mui.material.paper :refer [paper]]
            [reagent-mui.material.grid :refer [grid]]
            [reagent-mui.material.checkbox :refer [checkbox]]
            [reagent-mui.icons.wine-bar :refer [wine-bar]]
            [reagent-mui.icons.move-up :refer [move-up]]
            [reagent-mui.material.form-control-label :refer
             [form-control-label]]
            [wine-cellar.common :as common]
            [wine-cellar.utils.vintage :refer
             [tasting-window-status tasting-window-color]]
            [wine-cellar.views.components :refer [bottle-menu quantity-control]]
            [wine-cellar.state :as app-state]
            [wine-cellar.theme :as theme]
            [wine-cellar.api :as api]
            [wine-cellar.nav :as nav]))

;; Utility functions
(defn get-rating-color
  [rating]
  (cond (>= rating 95) theme/gold
        (>= rating 90) "primary.main"
        (>= rating 85) "#B0BEC5" ;; Blue Grey
        :else "#9E9E9E")) ;; Grey

(defn- dot-join
  "Joins a sequence of strings with a dot separator, filtering out nils/empties."
  [items]
  (->> items
       (remove str/blank?)
       (str/join " • ")))

(defn wine-thumbnail
  "The label photo, run down the card's whole left edge so the bottle is what
   you recognise a wine by while scrolling."
  [wine]
  [box
   {:sx {:width {:xs 96 :sm 112}
         :flexShrink 0
         :alignSelf "stretch"
         :minHeight 150
         :bgcolor "background.default"
         :display "flex"
         :alignItems "center"
         :justifyContent "center"}}
   (if-let [src (api/wine-thumbnail-url wine)]
     [box
      {:component "img"
       :src src
       :alt ""
       :loading "lazy"
       :decoding "async"
       :sx {:width "100%" :height "100%" :objectFit "cover" :display "block"}}]
     [wine-bar {:sx {:color "text.disabled" :fontSize 32}}])])

(defn- vintage-line
  [wine]
  (let [{:keys [vintage disgorgement_year]} wine]
    [box {:sx {:display "flex" :alignItems "baseline" :gap 1 :pr 5}}
     [typography
      {:component "span"
       :sx {:fontFamily theme/serif
            :fontWeight 700
            :fontSize "1.6rem"
            :lineHeight 1
            :fontVariantNumeric "lining-nums"
            :color "primary.light"}} (or vintage "NV")]
     (when (and disgorgement_year (not= disgorgement_year vintage))
       [typography {:component "span" :variant "body2" :color "text.secondary"}
        (str "disgorged " disgorgement_year)])]))

(defn wine-basic-info
  [wine]
  [box {:sx {:mb 1}} [vintage-line wine]
   [typography {:component "h3" :sx (assoc theme/card-title :mt 0.5)}
    (:producer wine)]
   [typography
    {:sx {:fontFamily theme/serif :fontSize "1.05rem" :lineHeight 1.25}}
    (:name wine)]])

(defn wine-geography-info
  [wine]
  (let [{:keys [style region appellation appellation_tier]} wine
        ;; Deduplicate: if appellation is the same as region, don't show
        ;; both
        display-appellation (when-not (= region appellation) appellation)
        ;; Combine appellation and tier if both exist
        app-with-tier (if (and display-appellation appellation_tier)
                        (str display-appellation " " appellation_tier)
                        (or display-appellation appellation_tier))
        line-text (dot-join [style region app-with-tier])]
    (when-not (str/blank? line-text)
      [grid {:item true :xs 12}
       [typography {:variant "body2" :sx {:mb 0.3}} line-text]])))

(defn wine-classification-line
  [wine]
  (let [{:keys [classification designation]} wine
        line-text (dot-join [classification designation])]
    (when-not (str/blank? line-text)
      [grid {:item true :xs 12}
       [typography {:variant "body2" :color "text.secondary" :sx {:mb 0.3}}
        line-text]])))

(defn wine-specs-line
  [wine]
  (let [location (:location wine)
        price (when-let [p (:price wine)]
                (gstring/format "$%.0f" (js/Number p)))
        abv (when-let [a (:alcohol_percentage wine)] (str a "%"))
        dosage (when-let [d (:dosage wine)]
                 (str (js/Math.round (js/Number d)) " g/L"))
        line-text (dot-join [location price abv dosage])]
    (when-not (str/blank? line-text)
      [grid {:item true :xs 12}
       [typography {:variant "body2" :color "text.secondary" :sx {:mb 0.3}}
        line-text]])))

(defn wine-varieties-info
  [wine]
  (when-let [varieties (seq (:varieties wine))]
    [grid {:item true :xs 12}
     [box
      {:sx {:display "grid"
            :gridTemplateColumns "auto auto"
            :justifyContent "start"
            :columnGap 1
            :rowGap 0.3
            :mb 0.3}}
      (let [sorted-varieties (sort-by #(or (:percentage %) 0) > varieties)]
        (for [[idx v] (map-indexed vector sorted-varieties)]
          ^{:key (str (:name v) idx)}
          [:<>
           [typography
            {:variant "body2" :color "text.secondary" :sx {:lineHeight 1.2}}
            (:name v)]
           (when (:percentage v)
             [typography
              {:variant "body2"
               :sx {:fontWeight "bold"
                    :color "#ffffff"
                    :lineHeight 1.2
                    :textAlign "right"}}
              (str (js/Math.round (:percentage v)) "%")])]))]]))

(defn wine-details-grid
  [wine]
  [grid {:container true :spacing 0.5} ;; Reduced spacing
   [wine-geography-info wine] [wine-classification-line wine]
   [wine-specs-line wine] [wine-varieties-info wine]])

(defn internal-rating-badge
  [rating]
  [box
   {:sx {:display "flex"
         :alignItems "center"
         :px 1.5
         :py 0.4
         :borderRadius "20px"
         :border "1px solid"
         :bgcolor (theme/tint :rose 0.08)
         :borderColor (theme/tint :rose 0.2)}}
   [typography
    {:sx {:color (get-rating-color rating) :fontWeight "bold" :mr 0.5}}
    (str rating)]
   [typography {:variant "caption" :sx {:color "text.secondary"}}
    "(Internal)"]])

(defn external-rating-badge
  [rating]
  [box
   {:sx {:display "flex"
         :alignItems "center"
         :px 1.5
         :py 0.4
         :borderRadius "20px"
         :border "1px solid"
         :borderColor (theme/tint :rose 0.12)}}
   [typography
    {:sx {:color (get-rating-color rating) :fontWeight "bold" :mr 0.5}}
    (str rating)]
   [typography {:variant "caption" :sx {:color "text.secondary"}}
    "(External)"]])

(defn wine-rating-display
  [wine]
  (let [internal-rating (:latest_internal_rating wine)
        external-rating (:average_external_rating wine)]
    (when (or internal-rating external-rating)
      [box {:sx {:display "flex" :alignItems "center"}}
       [box
        {:sx {:display "flex" :alignItems "center" :gap 0.5 :flexWrap "wrap"}}
        (when internal-rating [internal-rating-badge internal-rating])
        (when external-rating [external-rating-badge external-rating])]])))

(defn- tasting-window-bg
  [status]
  (case status
    :too-young "rgba(159,180,199,0.12)"
    :ready "rgba(216,184,99,0.12)"
    :too-old "rgba(208,138,92,0.12)"
    "transparent"))

(defn wine-tasting-window
  [status drink-from-year drink-until-year]
  [box {:sx {:display "flex" :alignItems "center"}}
   [box
    {:sx {:color (tasting-window-color status)
          :fontWeight "medium"
          :display "flex"
          :alignItems "center"}}
    [box
     {:sx {:display "flex"
           :alignItems "center"
           :bgcolor (tasting-window-bg status)
           :borderRadius "20px"
           :px 1
           :py 0.2}}
     (when drink-from-year
       [typography {:variant "body2" :sx {:lineHeight 1.2}}
        (str drink-from-year)])
     (when (and drink-from-year drink-until-year)
       [typography {:variant "body2" :sx {:lineHeight 1.2 :mx 0.5}} "—"])
     (when drink-until-year
       [typography {:variant "body2" :sx {:lineHeight 1.2}}
        (str drink-until-year)])]]])

(defn wine-bottom-info
  [wine]
  [box {:sx {:mt "auto" :pt 0.5 :borderTop "1px solid rgba(0,0,0,0.08)"}}
   ;; Rating row
   [wine-rating-display wine]])

;; Using quantity-control from components.cljs

(defn wine-verification-checkbox
  [app-state wine]
  [form-control-label
   {:control (r/as-element [checkbox
                            {:checked (boolean (:verified wine))
                             :size "small"
                             :onChange
                             (fn [e]
                               (let [new-verified (.. e -target -checked)]
                                 (api/update-wine app-state
                                                  (:id wine)
                                                  {:verified new-verified})))}])
    :label "Verified"
    :sx {:ml 0 :mr 1}}])

(defn open-bottle-badge
  "Small badge showing estimated oz remaining in the Coravin-open bottle."
  [wine]
  (when (:open_bottle_opened_at wine)
    (let [bottle-oz (common/bottle-format->oz (:bottle_format wine))
          poured (or (some-> (:open_bottle_oz_poured wine)
                             js/parseFloat)
                     0)
          remaining (max 0 (js/Math.round (- bottle-oz poured)))]
      [box
       {:sx {:display "flex"
             :alignItems "center"
             :gap 0.25
             :px 0.75
             :py 0.25
             :borderRadius 1
             :border (str "1px solid " (theme/tint :rose 0.4))
             :color "primary.light"
             :fontSize "0.875rem"
             :whiteSpace "nowrap"}} [wine-bar {:sx {:fontSize "0.9rem"}}]
       [box {:component "span"} (str "~" remaining "oz left")]])))

(defn out-badge
  "Count of bottles taken out of the cellar but not drunk yet; clicking it
   offers to put them back."
  [_app-state _wine]
  (let [anchor-el (r/atom nil)]
    (fn [app-state wine]
      (let [n (common/out-count wine)]
        (when (pos? n)
          [:<>
           [box
            {:component "button"
             :type "button"
             :title (str n " out of the cellar")
             :aria-label (str n " out of the cellar")
             :aria-haspopup "menu"
             :onClick #(reset! anchor-el (.-currentTarget %))
             :sx {:display "flex"
                  :alignItems "center"
                  :gap 0.25
                  :px 0.75
                  :py 0.25
                  :borderRadius 1
                  :border "1px solid rgba(255, 255, 255, 0.2)"
                  :background "none"
                  :color "text.secondary"
                  :font "inherit"
                  :fontSize "0.875rem"
                  :whiteSpace "nowrap"
                  :cursor "pointer"
                  ":hover" {:backgroundColor "action.hover"}}}
            [move-up {:sx {:fontSize "0.9rem"}}] [box {:component "span"} n]]
           [bottle-menu app-state wine anchor-el #{:put-back}]])))))

(defn wine-quantity-display
  [app-state wine]
  (let [quantity (:quantity wine)
        original-quantity (:original_quantity wine)
        open? (boolean (:open_bottle_opened_at wine))
        full-count (max 0 (- quantity (if open? 1 0)))
        display-text (if original-quantity
                       (str full-count "/" original-quantity)
                       (str full-count))]
    [box {:sx {:display "flex" :alignItems "center" :gap 1}}
     (when open? [open-bottle-badge wine]) [out-badge app-state wine]
     [quantity-control app-state (:id wine) quantity display-text
      original-quantity
      {:mode :card :minus-icon [wine-bar {:fontSize "small"}] :wine wine}]]))

(defn wine-controls
  [app-state wine status drink-from-year drink-until-year show-verification?]
  [box {:sx {:mt 0.5}}
   ;; Top row: drinking window + quantity
   [box
    {:sx {:display "flex"
          :justifyContent "space-between"
          :alignItems "center"
          :flexWrap "wrap"
          :gap 0.5}}
    ;; Left side: drinking window
    [wine-tasting-window status drink-from-year drink-until-year]
    ;; Right side: quantity
    [wine-quantity-display app-state wine]]
   ;; Bottom row: verification checkbox (when enabled)
   (when show-verification?
     [box {:sx {:mt 0.5}} [wine-verification-checkbox app-state wine]])])

(defn- wine-style-border-color
  [style]
  (case style
    "Red" "rgba(160, 50, 65, 0.75)"
    "White" "rgba(200, 170, 65, 0.75)"
    "Rosé" "rgba(220, 125, 140, 0.75)"
    "Sparkling" "rgba(190, 185, 210, 0.7)"
    "Orange" "rgba(190, 115, 45, 0.75)"
    "rgba(120, 80, 90, 0.4)"))

(defn- wine-style-background
  [style]
  (case style
    "Red" "linear-gradient(to right, rgba(114,47,55,0.05), transparent)"
    "White" "linear-gradient(to right, rgba(180,150,55,0.05), transparent)"
    "Rosé" "linear-gradient(to right, rgba(200,95,110,0.05), transparent)"
    "Sparkling" "linear-gradient(to right, rgba(180,175,200,0.04), transparent)"
    "Orange" "linear-gradient(to right, rgba(175,105,40,0.05), transparent)"
    nil))

(defn- wine-selection-checkbox
  [app-state wine checked?]
  (when-let [wine-id (:id wine)]
    [box
     {:sx {:position "absolute"
           :top 8
           :right 8
           :zIndex 2
           :backgroundColor "rgba(0,0,0,0.24)"
           :borderRadius 2}
      :on-click #(.stopPropagation %)}
     [checkbox
      {:checked checked?
       :color "primary"
       :size "small"
       :inputProps {:aria-label "Select wine"}
       :on-change
       (fn [event]
         (let [checked (.. event -target -checked)]
           (app-state/toggle-wine-selection! app-state wine-id checked)))}]]))

(defn wine-card
  "Takes selection and checkbox visibility as arguments rather than reading
   them from app-state, so a card re-renders only when its own inputs change
   — not on every keystroke elsewhere in the app."
  [app-state wine {:keys [selected? show-verification?]}]
  (let [status (tasting-window-status wine)
        drink-from-year (:drink_from_year wine)
        drink-until-year (:drink_until_year wine)]
    [paper
     {:elevation (if selected? 6 2)
      :sx (cond-> {:mb 2
                   :borderRadius 2
                   :position "relative"
                   :overflow "hidden"
                   :transition "transform 0.2s, box-shadow 0.2s"
                   :height "100%"
                   :display "flex"
                   :borderLeft (str "3px solid "
                                    (wine-style-border-color (:style wine)))
                   :backgroundImage (wine-style-background (:style wine))
                   :cursor "pointer"
                   ":hover" {:transform "translateY(-2px)" :boxShadow 4}}
            selected? (assoc :border "1px solid rgba(144,202,249,0.65)"))
      :onClick #(nav/go-wine-detail! (:id wine))}
     [wine-selection-checkbox app-state wine (boolean selected?)]
     [wine-thumbnail wine]
     [box
      {:sx {:flex 1 :minWidth 0 :p 1.5 :display "flex" :flexDirection "column"}}
      [wine-basic-info wine] [wine-details-grid wine]
      [box {:sx {:mt "auto"}} [wine-bottom-info wine]]
      [box
       {:onClick (fn [e] (.stopPropagation e)) ;; Prevent card click when
                                               ;; interacting with
                                               ;; controls
        :sx {:width "100%"}}
       [wine-controls app-state wine status drink-from-year drink-until-year
        show-verification?]]]]))

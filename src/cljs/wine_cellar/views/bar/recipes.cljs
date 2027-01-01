(ns wine-cellar.views.bar.recipes
  (:require
    [wine-cellar.views.components.summary :refer [detail-actions summary-card]]
    [wine-cellar.utils.formatting :refer [join-meta]]
    [wine-cellar.views.components.placeholders :refer [empty-state]]
    [clojure.string :as str]
    [reagent.core :as r]
    [reagent-mui.material.box :refer [box]]
    [reagent-mui.material.dialog :refer [dialog]]
    [reagent-mui.material.dialog-title :refer [dialog-title]]
    [reagent-mui.material.dialog-content :refer [dialog-content]]
    [reagent-mui.material.dialog-actions :refer [dialog-actions]]
    [reagent-mui.material.paper :refer [paper]]
    [reagent-mui.material.typography :refer [typography]]
    [reagent-mui.material.button :refer [button]]
    [reagent-mui.material.icon-button :refer [icon-button]]
    [reagent-mui.material.chip :refer [chip]]
    [reagent-mui.material.rating :refer [rating]]
    [reagent-mui.material.circular-progress :refer [circular-progress]]
    [reagent-mui.material.checkbox :refer [checkbox]]
    [reagent-mui.icons.local-florist :refer [local-florist]]
    [reagent-mui.material.form-control-label :refer [form-control-label]]
    [reagent-mui.icons.add :refer [add]]
    [reagent-mui.icons.delete :refer [delete]]
    [reagent-mui.icons.local-bar :refer [local-bar]]
    [reagent-mui.icons.fullscreen :refer [fullscreen] :rename
     {fullscreen fullscreen-icon}]
    [reagent-mui.material.tooltip :refer [tooltip]]
    [reagent-mui.icons.star :refer [star] :rename {star star-icon}]
    [reagent-mui.icons.wine-bar :refer [wine-bar]]
    [reagent-mui.icons.swap-horiz :refer [swap-horiz]]
    [reagent-mui.icons.menu-book :refer [menu-book]]
    [reagent-mui.icons.notes :refer [notes] :rename {notes notes-icon}]
    [wine-cellar.common :as common]
    [wine-cellar.recipe-wine :as recipe-wine]
    [wine-cellar.state :as state]
    [wine-cellar.theme :as theme]
    [wine-cellar.utils.filters :refer [normalize-search-term normalize-text]]
    [wine-cellar.views.bar.matching :as matching]
    [wine-cellar.views.bar.recipe-mode :as recipe-mode]
    [wine-cellar.views.bar.inventory :as inv]
    [wine-cellar.views.bar.spirits :refer
     [category-filter-bar subcategory-filter-bar category-labels filter-chip-sx
      filters-toggle-chip active-filter-chips]]
    [wine-cellar.views.components :refer
     [editable-text-field editable-autocomplete-field search-text-field
      detail-section]]
    [wine-cellar.views.components.form :refer [bound-text-field text-field]]
    [wine-cellar.api :as api]
    [wine-cellar.views.components.confirm :refer [confirm!]]
    [wine-cellar.dom :as dom]
    [wine-cellar.nav :as nav]))

(defn- recipe-search-text
  [r]
  (->> (concat [(:name r) (:source r) (:caption r) (:description r)
                (:instructions r) (:notes r)]
               (:tags r)
               (map :name (:ingredients r)))
       (filter some?)
       (str/join " ")))

(defn- linked-inventory-items
  "Ingredients tab items an ingredient line points at: its explicit links
   when it has them, otherwise a name match (\"fresh lime juice\" finds the
   \"lime juice\" item)."
  [inventory-items {:keys [name inventory_item_ids]}]
  (let [id-set (set inventory_item_ids)
        linked (filterv #(id-set (:id %)) inventory-items)]
    (if (seq linked)
      linked
      (filterv #(matching/name-matches? (:name %) name) inventory-items))))

(defn- view-inventory-from-recipe!
  "Go to the Ingredients tab to stock an ingredient, with the items it points at
   highlighted. When it points at none, leaves the add form prefilled with the
   ingredient's name so the missing item can be created on the spot — that
   prefill is a one-shot the URL has no business carrying."
  [app-state inventory-items ingredient]
  (let [ids (mapv :id (linked-inventory-items inventory-items ingredient))]
    (when (empty? ids)
      (swap! app-state assoc-in
        [:bar :new-inventory-item]
        {:name (str/trim (or (:name ingredient) ""))
         :category (if (:garnish ingredient) "garnish" "other")}))
    (nav/go-bar-inventory-items! ids)))

(defn- add-ingredient-from-recipe!
  "Open the add form for a recipe line that has no entry in the bar, filled in
   with what the line says about it. Spirits go to the Spirits tab, everything
   else to the Ingredients tab."
  [app-state inventory-items {:keys [name spirit] :as ingredient}]
  (if-let [category (if spirit
                      (some-> (:category spirit)
                              str/lower-case)
                      (matching/ingredient-spirit-category name))]
    (do (swap! app-state update
          :bar assoc
          :new-spirit {:name (str/trim (or name ""))
                       :category category
                       :subcategory (:subcategory spirit)}
          :show-spirit-form? true)
        (nav/go-bar-spirits!))
    (view-inventory-from-recipe! app-state inventory-items ingredient)))

(defn- view-cellar-from-recipe!
  "Show the wine list narrowed to the styles a recipe's wine calls for."
  [app-state {:keys [styles]}]
  (swap! app-state assoc
    :filters (assoc (:filters state/initial-app-state) :styles styles)
    :show-out-of-stock? false)
  (nav/go-wines!))

(defn- make-row
  "Ingredient row in the form's draft: a stable identity for its React key,
   and the ingredient itself, which keeps keys like :spirit and
   :inventory_item_ids that the form doesn't show"
  [ingredient]
  {:row-id (random-uuid) :ingredient ingredient})

(defn- ingredient-row
  [draft idx on-remove]
  [box {:sx {:display "flex" :gap 1 :mb 1 :alignItems "center"}}
   [bound-text-field draft [:rows idx :ingredient :name]
    {:label "Ingredient" :sx {:flex 3}}]
   [bound-text-field draft [:rows idx :ingredient :amount]
    {:label "Amount" :sx {:flex 2}}]
   [bound-text-field draft [:rows idx :ingredient :unit]
    {:label "Unit" :sx {:flex 1.5}}]
   [icon-button {:size "small" :color "error" :on-click on-remove}
    [delete {:fontSize "small"}]]])

(defn- row-ids [draft] (mapv :row-id (:rows @draft)))

(defn recipe-form
  [app-state]
  (r/with-let
   [editing-id @(r/cursor app-state [:bar :editing-recipe-id]) recipe
    (if editing-id
      (first (filter #(= (:id %) editing-id)
                     @(r/cursor app-state [:bar :recipes])))
      @(r/cursor app-state [:bar :new-recipe])) draft
    (r/atom (-> (select-keys recipe
                             [:name :source :caption :description :instructions
                              :notes])
                (assoc :tags (when (seq (:tags recipe))
                               (str/join ", " (:tags recipe)))
                       :rows (mapv make-row (:ingredients recipe)))))
    add-ingredient! #(swap! draft update :rows conj (make-row {}))
    remove-ingredient!
    (fn [row-id]
      (swap! draft update
        :rows
        (fn [rs] (vec (remove #(= (:row-id %) row-id) rs))))) cancel!
    (fn []
      (if editing-id
        (swap! app-state assoc-in [:bar :editing-recipe-id] nil)
        (do (swap! app-state assoc-in [:bar :show-recipe-form?] false)
            (swap! app-state assoc-in [:bar :new-recipe] {:ingredients []}))))
    submit!
    (fn [e]
      (.preventDefault e)
      (let [{:keys [rows] tags-raw :tags :as fields} @draft
            tags (when (seq tags-raw) (mapv str/trim (str/split tags-raw #",")))
            ;; Timers are left out so the server reads them again from
            ;; edited instructions; sending the old ones back would keep
            ;; them.
            payload (merge (dissoc recipe :timers)
                           (dissoc fields :rows)
                           {:tags tags :ingredients (mapv :ingredient rows)})]
        ;; Saving an edit drops :editing-recipe-id, and the URL still names
        ;; the recipe, so its detail view comes back on its own.
        (if editing-id
          (api/update-cocktail-recipe app-state editing-id payload)
          (api/create-cocktail-recipe app-state payload))))]
   [paper
    {:elevation 2 :sx {:p 2 :mb 2 :borderLeft "4px solid rgba(114,47,55,0.5)"}}
    [:form {:on-submit submit!}
     [typography {:variant "h6" :sx {:mb 2 :color "primary.main"}}
      (if editing-id "Edit Recipe" "Add Recipe")]
     [box {:sx {:display "flex" :gap 1.5 :flexWrap "wrap"}}
      [box {:sx {:flex "2 1 200px"}}
       [bound-text-field draft [:name] {:label "Recipe Name"}]]
      [box {:sx {:flex "1 1 200px"}}
       [bound-text-field draft [:source] {:label "Source"}]]
      [box {:sx {:flex "1 1 200px"}}
       [bound-text-field draft [:tags] {:label "Tags (comma-separated)"}]]
      [box {:sx {:flex "3 1 400px"}}
       [bound-text-field draft [:caption]
        {:label "Caption"
         :helper-text "One-line summary shown on the recipe card"}]]
      [box {:sx {:flex "3 1 400px"}}
       [bound-text-field draft [:description]
        {:label "Description" :multiline true :min-rows 3 :max-rows 12}]]]
     [typography {:variant "subtitle2" :sx {:mb 1 :mt 0.5 :fontWeight 600}}
      "Ingredients"]
     ;; only the row ids here: typing in a row must not re-render the form
     (map-indexed (fn [idx row-id]
                    ^{:key (str row-id)}
                    [ingredient-row draft idx #(remove-ingredient! row-id)])
                  @(r/track row-ids draft))
     [button
      {:variant "outlined"
       :size "small"
       :start-icon (r/as-element [add])
       :on-click add-ingredient!
       :sx {:mb 2}} "Add Ingredient"]
     [bound-text-field draft [:instructions]
      {:label "Instructions" :multiline true :rows 4 :sx {:mb 1}}]
     [bound-text-field draft [:notes]
      {:label "Notes" :multiline true :min-rows 3 :max-rows 12 :sx {:mb 1}}]
     [box {:sx {:display "flex" :gap 1 :justifyContent "flex-end"}}
      [button {:variant "outlined" :on-click cancel!} "Cancel"]
      [button {:type "submit" :variant "contained" :color "primary"}
       (if editing-id "Save" "Add")]]]]))

(defn- save-field!
  [app-state recipe field value]
  (api/update-cocktail-recipe app-state (:id recipe) {field value}))

(defn- recipe-rating
  [{:keys [value on-change read-only? size]}]
  [rating
   {:value (when value (/ value 2))
    :precision 0.5
    :max 5
    :size (or size "small")
    :read-only (boolean read-only?)
    :sx {"& .MuiRating-iconFilled" {:color theme/gold}
         "& .MuiRating-iconHover" {:color "#FFE082"}
         "& .MuiRating-iconEmpty" {:color "text.secondary" :opacity 0.55}}
    :on-change (when-not read-only?
                 (fn [_ v] (on-change (when v (int (* v 2))))))}])

(defn- ingredient-mark
  "Glyph + color for an ingredient's makeability status."
  [status]
  (case status
    :missing {:glyph "✗" :color (theme/tint :amber 0.95)}
    :wine {:glyph [wine-bar {:sx {:fontSize "1rem" :verticalAlign "-0.15em"}}]
           :color (theme/tint :rose 0.95)}
    (:absent :absent-garnish) {:glyph "+" :color (theme/tint :amber 0.95)}
    :missing-garnish {:glyph "~" :color "text.secondary"}
    {:glyph "✓" :color (theme/tint :green 0.85)}))

(def ^:private chip-rgb
  "The accent as a bare R,G,B triple, so chips can build their fill, border and
   text at their own alpha levels."
  "232,195,200")

(defn- ingredient-link-chips
  "Chips for the inventory items an ingredient is linked to, colored and iconed
   by the item's category to match the Ingredients tab. Dimmed with an
   \"out of stock\" suffix when not on hand. Clicking one opens that tab with
   the item highlighted, so stock can be corrected there. Dangling ids (item
   since deleted) are skipped."
  [app-state inventory-items ingredient]
  (let [id-set (set (:inventory_item_ids ingredient))
        ;; in-stock first, out-of-stock pushed to the right (stable within
        ;; each)
        linked (->> inventory-items
                    (filter #(id-set (:id %)))
                    (sort-by (complement :have_it)))]
    (when (seq linked)
      [box {:sx {:display "flex" :flexWrap "wrap" :gap 0.5 :mt 0.25 :mb 0.25}}
       (for [item linked
             :let [out? (not (:have_it item))
                   rgb chip-rgb
                   icon (get inv/category-icons
                             (:category item)
                             (get inv/category-icons "other"))]]
         ^{:key (:id item)}
         [chip
          {:label (str (:name item) (when out? " · out of stock"))
           :size "small"
           :clickable true
           :on-click #(view-inventory-from-recipe!
                       app-state
                       inventory-items
                       (assoc ingredient :inventory_item_ids [(:id item)]))
           :icon (when icon
                   (r/as-element [icon
                                  {:sx {:fontSize "1rem"
                                        :color (str (theme/tint rgb 0.95)
                                                    " !important")}}]))
           :sx (merge
                {:height 28 :letterSpacing "0.02em" :opacity (if out? 0.55 1)}
                (theme/chip-sx rgb))}])])))

(defn- bottle-chip
  "Clickable chip for a bottle under a spirit ingredient. `:dim?` dims it and
   prefixes a `~`; `:suffix` appends a ` · <suffix>` note (\"out of stock\" for
   an unavailable link); `:star?` marks a recipe-preferred bottle with a gold
   star; `:alt?` marks a variation/alternative bottle with a swap icon."
  [spirit {:keys [dim? suffix star? alt?]}]
  (let [base (str/join " · "
                       (filter seq [(:distillery spirit) (:name spirit)]))]
    [chip
     {:label (str (when dim? "~ ") base (when (seq suffix) (str " · " suffix)))
      :size "small"
      :clickable true
      :icon (cond star? (r/as-element [star-icon
                                       {:sx {:fontSize "1rem"
                                             :color (str (theme/tint :gold 0.85)
                                                         " !important")}}])
                  alt? (r/as-element [swap-horiz
                                      {:sx {:fontSize "1rem"
                                            :color (str (theme/tint :gold 0.6)
                                                        " !important")}}]))
      :on-click #(nav/go-bar-spirit! (:id spirit))
      :sx (merge {:height 28 :letterSpacing "0.02em" :opacity (if dim? 0.55 1)}
                 (theme/chip-sx :rose))}]))

(def ^:private max-bottle-chips
  "Bottle chips shown per ingredient before collapsing behind '+N more'."
  4)

(defn- bottle-chip-list
  "Renders a seq of bottle chips, collapsing everything past `limit` behind a
   '+N more' toggle chip so a deep bench (a dozen bourbons) doesn't flood the
   ingredient line. A single overflow chip isn't worth a toggle, so the
   collapse only kicks in past limit+1."
  [_limit _chips]
  (let [expanded? (r/atom false)]
    (fn [limit chips]
      (let [chips (vec chips)
            n (count chips)
            over? (> n (inc limit))
            shown
            (if (and over? (not @expanded?)) (subvec chips 0 limit) chips)]
        [:<> (seq shown)
         (when over?
           [chip
            {:label (if @expanded? "show fewer" (str "+" (- n limit) " more"))
             :size "small"
             :clickable true
             :on-click #(swap! expanded? not)
             :sx {:height 28
                  :letterSpacing "0.02em"
                  :color "rgba(232,195,200,0.7)"
                  :bgcolor "transparent"
                  :border "1px dashed rgba(232,195,200,0.35)"
                  "@media (hover: hover)"
                  {"&:hover" {:bgcolor "rgba(232,195,200,0.1)"}}}}])]))))

(defn- spirit-bottle-chips
  "Bottle chips for an ingredient's spirit spec, from precomputed
   bottles-for-line tiers. A named bottle (:spirit_id) shows alone, even when
   out of stock; otherwise owned category/subcategory matches show. No
   cross-subcategory substitutes — the category chip is the browse path.
   Bottles the recipe text itself recommends (the spec's
   :preferred_spirit_ids) sort first with a gold star, then bottles it
   offers as character-changing variations (:alternate_spirit_ids) with a
   swap icon; when any are on hand the collapsed view shows just the
   marked ones — the rest of the bench waits behind '+N more'. nil when
   nothing's on hand."
  [{:keys [preferred_spirit_ids alternate_spirit_ids]} {:keys [exact sub]}]
  (let [owned? (fn [b] (pos? (or (:quantity b) 1)))
        exact-in (filter owned? exact)
        exact-out (remove owned? exact)
        pref? (comp (set preferred_spirit_ids) :id)
        alt? (fn [b] (and ((set alternate_spirit_ids) (:id b)) (not (pref? b))))
        rank (fn [b]
               (cond (pref? b) 0
                     (alt? b) 1
                     :else 2))
        sub (sort-by rank sub)
        n-marked (count (remove #(= 2 (rank %)) sub))]
    (cond (seq exact-in) [bottle-chip-list max-bottle-chips
                          (for [b exact-in]
                            ^{:key (str "s-" (:id b))} [bottle-chip b {}])]
          ;; Named bottle out of stock: show only it (dimmed, "out of
          ;; stock"); explore alternatives via the category chip.
          (seq exact-out) [bottle-chip-list max-bottle-chips
                           (for [b exact-out]
                             ^{:key (str "x-" (:id b))}
                             [bottle-chip b
                              {:dim? true :suffix "out of stock"}])]
          (seq sub)
          [bottle-chip-list (if (pos? n-marked) n-marked max-bottle-chips)
           (for [b sub]
             ^{:key (str "s-" (:id b))}
             [bottle-chip b {:star? (boolean (pref? b)) :alt? (alt? b)}])]
          :else nil)))

(defn- spirit-category-chip
  "Clickable taxonomy chip (e.g. \"Dry Gin\") that opens the Spirits tab
   filtered to that category/subcategory. When nothing matching the spec is
   owned (per the bottles-for-line tiers), opens the whole category instead so
   the user can browse it and judge substitutions themselves."
  [{:keys [category subcategory]} {:keys [exact sub]}]
  (let [owned? (fn [b] (pos? (or (:quantity b) 1)))
        none-owned? (and (empty? (filter owned? exact)) (empty? sub))
        ;; "other" is a catch-all; when a subcategory names the spirit
        ;; (e.g. "Absinthe") show just that rather than "Absinthe Other".
        label (if (and (= category "other") (seq subcategory))
                subcategory
                (str (when (seq subcategory) (str subcategory " "))
                     (get category-labels category category)))]
    [chip
     {:label label
      :size "small"
      :clickable true
      :on-click
      #(nav/go-bar-spirit-category! category (when-not none-owned? subcategory))
      :sx (merge {:height 28 :letterSpacing "0.02em"}
                 (theme/chip-sx chip-rgb))}]))

(defn- cellar-chip
  "What the cellar has for a wine ingredient, opening the wine list on it."
  [app-state wines wine]
  (let [n (recipe-wine/cellar-count wines wine)
        any? (pos? n)]
    [chip
     {:label (str (:label wine) " · " (if any? n "none") " in cellar")
      :size "small"
      :clickable any?
      :on-click (when any? #(view-cellar-from-recipe! app-state wine))
      :sx (merge {:height 28 :letterSpacing "0.02em" :opacity (if any? 1 0.55)}
                 (theme/chip-sx chip-rgb))}]))

(defn- ingredients-list
  [app-state recipe statuses inventory-items spirits wines]
  [box {:component "ul" :sx {:mt 0 :mb 0 :pl 2.5 :listStyleType "none"}}
   (map-indexed
    (fn [idx {:keys [amount unit name spirit] :as ingredient}]
      (let [status (get statuses name)
            absent? (contains? #{:absent :absent-garnish} status)
            wine (when (= status :wine) (recipe-wine/wine-ingredient name))
            {:keys [glyph color]} (ingredient-mark status)
            text (str/join " " (filter seq [amount unit name]))]
        ^{:key idx}
        [:li
         [typography
          {:variant "body2"
           :title (when absent? "Add to bar")
           :sx (when absent? {:cursor "pointer"})
           :on-click (when absent?
                       #(add-ingredient-from-recipe! app-state
                                                     inventory-items
                                                     ingredient))}
          [box
           {:component "span"
            :sx {:color color
                 :fontWeight 600
                 ;; one width for every mark, so the names line up
                 :display "inline-block"
                 :width "1em"
                 :mr 0.75
                 :ml -2}} glyph]
          ;; A non-spirit line is an Ingredients tab item, so tapping it
          ;; goes there to fix what's in stock. Spirit lines have their own
          ;; chips into the Spirits tab just below. A line with no entry in
          ;; the bar is tappable as a whole, + included, to add one, and
          ;; wine has its chip into the cellar.
          (if (or spirit absent? wine)
            text
            [box
             {:component "span"
              :sx {:cursor "pointer"
                   :textDecorationColor "rgba(255,255,255,0.25)"
                   "@media (hover: hover)" {"&:hover" {:textDecoration
                                                       "underline"}}}
              :on-click #(view-inventory-from-recipe! app-state
                                                      inventory-items
                                                      ingredient)} text])]
         (when wine
           [box {:sx {:mt 0.25 :mb 0.25}} [cellar-chip app-state wines wine]])
         ;; Wine only falls back on the bar's own chips when it's linked to
         ;; something there, such as a sherry that has run out.
         (if (and spirit
                  (or (nil? wine)
                      (seq (:exact (matching/bottles-for-line spirits
                                                              ingredient)))))
           (let [tiers (matching/bottles-for-line spirits ingredient)]
             [box
              {:sx {:display "flex"
                    :flexWrap "wrap"
                    :alignItems "center"
                    :gap 0.5
                    :mt 0.25
                    :mb 0.25}} [spirit-category-chip spirit tiers]
              (or (spirit-bottle-chips spirit tiers)
                  [typography
                   {:variant "body2"
                    :sx {:color "text.secondary" :fontStyle "italic"}}
                   "none on hand"])])
           [ingredient-link-chips app-state inventory-items ingredient])]))
    (:ingredients recipe))])

(defn- tags-editor
  [_app-state _recipe _all-tags]
  (let [editing? (r/atom false)]
    (fn [app-state recipe all-tags]
      (let [tags (:tags recipe)]
        (if @editing?
          [box {:sx {:mt 1}}
           [editable-autocomplete-field
            {:value (when (seq tags) tags)
             :options all-tags
             :multiple true
             :free-solo true
             :force-edit-mode? true
             :on-save (fn [v]
                        (-> (save-field! app-state recipe :tags (vec (or v [])))
                            (.then #(reset! editing? false))))
             :on-cancel #(reset! editing? false)
             :empty-text ""}]]
          [box
           {:sx {:display "flex"
                 :gap 0.5
                 :flexWrap "wrap"
                 :mt 1.25
                 :alignItems "center"
                 :cursor "pointer"
                 :borderRadius 1
                 :px 0.5
                 :mx -0.5
                 :py 0.25
                 "&:hover" {:bgcolor "action.hover"}}
            :on-click #(reset! editing? true)}
           (if (seq tags)
             (for [tag tags]
               ^{:key tag}
               [chip
                {:label tag
                 :size "small"
                 :sx (merge
                      (dissoc (theme/chip-sx :rose) "@media (hover: hover)")
                      {:height 28 :letterSpacing "0.02em" :cursor "pointer"})}])
             [typography
              {:variant "body2"
               :sx {:color "text.secondary" :fontStyle "italic"}}
              "+ Add tags"])])))))

(defn- not-in-bar-label [absent] (str "Not in bar: " (str/join ", " absent)))

(defn- makeable-badge
  "Green 'Ready to make' / amber 'Out of stock: … · Not in bar: …' chip from a
   match report, with a soft note on garnishes and wine (`no-wine` names what
   the cellar can't supply) appended when otherwise makeable."
  [{:keys [makeable? missing absent missing-garnishes]} no-wine]
  [box
   {:sx
    {:display "inline-flex" :alignItems "center" :flexWrap "wrap" :gap 0.75}}
   [chip
    {:label (if makeable?
              "Ready to make"
              (join-meta [(when (seq missing)
                            (str "Out of stock: " (str/join ", " missing)))
                          (when (seq absent) (not-in-bar-label absent))]))
     :size "small"
     ;; both lists together can outgrow a phone's width, so the chip wraps
     :sx {:height "auto"
          :minHeight 28
          "& .MuiChip-label" {:whiteSpace "normal" :py 0.25}
          :letterSpacing "0.02em"
          :bgcolor (theme/tint (if makeable? :green :amber) 0.15)
          :color (if makeable? "rgba(174,213,129,0.95)" "rgba(255,183,77,0.95)")
          :border (str "1px solid "
                       (theme/tint (if makeable? :green :amber) 0.4))}}]
   (when (and makeable? (or (seq missing-garnishes) (seq no-wine)))
     [typography
      {:variant "body2" :sx {:color "text.secondary" :fontStyle "italic"}}
      (join-meta [(when (seq missing-garnishes)
                    (str "no garnish: " (str/join ", " missing-garnishes)))
                  (when (seq no-wine)
                    (str "no wine: " (str/join ", " no-wine)))])])])

(defn- recipe-display
  [app-state recipe]
  (let [all-tags (->> @(r/cursor app-state [:bar :recipes])
                      (mapcat :tags)
                      (remove str/blank?)
                      distinct
                      sort
                      vec)
        bar @(r/cursor app-state [:bar])
        report (matching/recipe-match-report recipe
                                             (:spirits bar)
                                             (:inventory-items bar))
        wines @(r/cursor app-state [:wines])
        no-wine (->> (:ingredients recipe)
                     (map :name)
                     (filter #(= :wine (get-in report [:ingredient-status %])))
                     (filter #(zero? (recipe-wine/cellar-count
                                      wines
                                      (recipe-wine/wine-ingredient %))))
                     distinct)]
    [paper
     {:elevation 0
      :id (dom/recipe-id (:id recipe))
      :sx {:p 2 :mb 2 :bgcolor "transparent"}}
     (when @(r/cursor app-state [:bar :recipe-mode?])
       [recipe-mode/recipe-mode-dialog app-state recipe])
     ;; Identity row
     [box {:sx {:mb 2}}
      [box
       {:sx {:display "flex"
             :alignItems "flex-start"
             :justifyContent "space-between"
             :gap 1}}
       [box
        {:sx {:cursor "pointer"
              :flex 1
              :borderRadius 1
              :mx -0.5
              :px 0.5
              :py 0.25
              "&:hover" {:bgcolor "action.hover"}}
         :on-click #(nav/close-bar-recipe!)}
        [typography {:sx (assoc theme/detail-title :color "primary.light")}
         (:name recipe)]]
       [tooltip {:title "Recipe mode"}
        [icon-button
         {:size "small"
          :data-testid "recipe-mode-button"
          :sx {:color "text.secondary"}
          :on-click #(swap! app-state assoc-in [:bar :recipe-mode?] true)}
         [fullscreen-icon]]]]
      [box {:sx {:mt 0.5}}
       [editable-text-field
        {:value (:source recipe)
         :on-save #(save-field! app-state recipe :source %)
         :empty-text "Add source"
         :inline? true
         :display-sx {:color "text.secondary"}}]]
      [box {:sx {:mt 0.75 :display "flex" :alignItems "center"}}
       [recipe-rating
        {:value (:rating recipe)
         :size "medium"
         :on-change #(save-field! app-state recipe :rating %)}]]
      (when (seq (:ingredients recipe))
        [box {:sx {:mt 1}} [makeable-badge report no-wine]])
      [tags-editor app-state recipe all-tags]]
     ;; Caption (inline editable, no section header — sits as the lede)
     [box {:sx {:mb 1}}
      [editable-text-field
       {:value (:caption recipe)
        :on-save #(save-field! app-state recipe :caption %)
        :empty-text "Add a one-line caption..."
        :display-sx {:fontStyle "italic" :color "text.secondary"}}]]
     ;; Description — the longer headnote/story, below the caption
     [box {:sx {:mb 1}}
      [editable-text-field
       {:value (:description recipe)
        :on-save #(save-field! app-state recipe :description %)
        :empty-text "Add a description..."
        :text-field-props {:multiline true :minRows 3 :maxRows 12}
        :display-sx {:color "text.secondary"}}]]
     ;; Ingredients section
     [detail-section {:icon local-bar :label "Ingredients"}
      (if (seq (:ingredients recipe))
        [ingredients-list app-state recipe (:ingredient-status report)
         (:inventory-items bar) (:spirits bar) wines]
        [typography
         {:variant "body2" :sx {:color "text.secondary" :fontStyle "italic"}}
         "No ingredients yet — use Edit to add some."])]
     ;; Instructions section
     [detail-section {:icon menu-book :label "Instructions"}
      [editable-text-field
       {:value (:instructions recipe)
        :on-save #(save-field! app-state recipe :instructions %)
        :empty-text "Add preparation steps..."
        :text-field-props {:multiline true :rows 3}}]]
     ;; Notes section
     [detail-section {:icon notes-icon :label "Notes"}
      [editable-text-field
       {:value (:notes recipe)
        :on-save #(save-field! app-state recipe :notes %)
        :empty-text "Add tasting notes, tweaks, occasions..."
        :text-field-props {:multiline true :rows 3}}]]
     [detail-actions
      {:on-delete #(confirm! app-state
                             {:title (str "Delete \"" (:name recipe) "\"?")
                              :message "This recipe will be gone for good."
                              :confirm-label "Delete"
                              :danger? true
                              :on-confirm (fn []
                                            (nav/close-bar-recipe!)
                                            (api/delete-cocktail-recipe
                                             app-state
                                             (:id recipe)))})
       :on-done #(nav/close-bar-recipe!)}
      (let [refreshing? (= (:id recipe)
                           @(r/cursor app-state [:bar :refreshing-recipe-id]))]
        [button
         {:variant "outlined"
          :disabled refreshing?
          :start-icon (when refreshing?
                        (r/as-element [circular-progress {:size 16}]))
          :on-click
          (fn []
            (swap! app-state assoc-in [:bar :refreshing-recipe-id] (:id recipe))
            (-> (api/refresh-recipe-links app-state (:id recipe))
                (.finally #(swap! app-state assoc-in
                             [:bar :refreshing-recipe-id]
                             nil))))}
         (if refreshing? "Refreshing…" "Refresh links")])
      [button
       {:variant "outlined"
        ;; Editing stays on the recipe's own URL — the form is another way
        ;; of showing it, not another place — so Cancel lands back on the
        ;; detail rather than the list.
        :on-click
        #(swap! app-state assoc-in [:bar :editing-recipe-id] (:id recipe))}
       "Edit"]]]))

(defn- recipe-card
  "`absent` names the ingredients to call out as having no entry in the bar."
  [recipe absent]
  [summary-card
   {:title (:name recipe)
    :meta (join-meta (cons (when-let [r (:rating recipe)] (str "★ " (/ r 2)))
                           (:tags recipe)))
    :alert (when (seq absent) (not-in-bar-label absent))
    :blurb (or (:caption recipe) (:description recipe))
    :on-click #(nav/go-bar-recipe! (:id recipe))}])

(defn- recipe-name-field
  [edited-name default-name]
  [text-field
   {:label "Recipe Name"
    :value (or @edited-name default-name)
    :on-change #(reset! edited-name %)}])

(defn save-recipe-dialog
  [_app-state]
  (let [selected (r/atom nil)
        edited-name (r/atom nil)]
    (fn [app-state]
      (let [save-state @(r/cursor app-state [:chat :save-recipe])
            open? (boolean (:open? save-state))
            recipes (:recipes save-state)
            multi? (> (count recipes) 1)
            close! (fn []
                     (reset! selected nil)
                     (reset! edited-name nil)
                     (swap! app-state assoc-in [:chat :save-recipe] {}))
            _ (when (and open? (nil? @selected) (seq recipes))
                (reset! selected (set (range (count recipes)))))
            sel @selected
            save! (fn []
                    (doseq [idx (sort sel)]
                      (let [recipe (nth recipes idx)
                            recipe (if multi?
                                     recipe
                                     (assoc recipe
                                            :name
                                            (or (some-> @edited-name
                                                        str/trim
                                                        not-empty)
                                                (:name recipe))))]
                        (api/create-cocktail-recipe
                         app-state
                         (assoc recipe
                                :source
                                (or (:source recipe)
                                    (if (= :photo (:origin save-state))
                                      "Photo import"
                                      "AI Chat")))
                         {:open? (= 1 (count sel))})))
                    (close!)
                    ;; A single saved recipe opens itself, which is already
                    ;; a trip to the Recipes tab; a batch needs taking
                    ;; there.
                    (when (not= 1 (count sel)) (nav/go-bar-recipes!)))]
        [dialog {:open open? :on-close close! :max-width "sm" :full-width true}
         [dialog-title (if multi? "Save Recipes" "Save Recipe")]
         [dialog-content {:sx {:pt "12px !important"}}
          (if multi?
            (map-indexed
             (fn [idx recipe]
               ^{:key idx}
               [box {:sx {:mb 1}}
                [form-control-label
                 {:control (r/as-element
                            [checkbox
                             {:checked (boolean (contains? sel idx))
                              :on-change (fn []
                                           (swap! selected
                                             (fn [s]
                                               (if (contains? s idx)
                                                 (disj s idx)
                                                 (conj s idx)))))}])
                  :label
                  (r/as-element
                   [box
                    [typography {:variant "body1" :sx {:fontWeight 600}}
                     (:name recipe)]
                    [typography {:variant "body2" :sx {:color "text.secondary"}}
                     (str (count (:ingredients recipe)) " ingredients")]])}]])
             recipes)
            (let [recipe (first recipes)]
              [:<> [recipe-name-field edited-name (:name recipe)]
               (when (seq (:ingredients recipe))
                 [:<>
                  [typography {:variant "subtitle2" :sx {:mt 1.5 :mb 0.5}}
                   "Ingredients"]
                  [typography {:variant "body2" :sx {:color "text.secondary"}}
                   (str/join " · "
                             (map (fn [{:keys [amount unit name]}]
                                    (str/join " "
                                              (filter seq [amount unit name])))
                                  (:ingredients recipe)))]])]))]
         [dialog-actions [button {:on-click close!} "Cancel"]
          [button
           {:variant "contained"
            :on-click save!
            :disabled (and multi? (empty? sel))}
           (if multi?
             (str "Save Selected (" (count sel) ")")
             "Save to Recipes")]]]))))

(defn- tag-filter-bar
  [selected-tags all-tags]
  (let [selected @selected-tags]
    [box
     {:sx
      {:display "flex" :gap 0.5 :flexWrap "wrap" :alignItems "center" :mb 1.5}}
     (for [tag all-tags]
       (let [active? (contains? selected tag)]
         ^{:key tag}
         [chip
          {:label tag
           :size "small"
           :clickable true
           :on-click
           #(swap! selected-tags
              (fn [s] (if (contains? s tag) (disj s tag) (conj s tag))))
           :sx (filter-chip-sx active?)}]))
     (when (seq selected)
       [button
        {:size "small"
         :sx {:ml 0.5 :minWidth 0 :px 1}
         :on-click #(reset! selected-tags #{})} "clear"])]))

(defn- makeable-filter-chip
  "Single four-state makeability toggle: clicking cycles
   All recipes (neutral) → Makeable (green) → Missing (orange) → Not in bar
   (orange) → back. Missing is anything you can't make now; Not in bar narrows
   that to recipes calling for something with no entry at all."
  [makeable-filter on-change]
  (let [mode @makeable-filter
        active? (some? mode)
        [label rgb] (case mode
                      :makeable ["Makeable" "139,195,74"]
                      :missing ["Missing" "255,167,38"]
                      :absent ["Not in bar" "255,167,38"]
                      ["All recipes" "232,195,200"])]
    [chip
     {:label label
      :size "small"
      :clickable true
      :on-click
      (fn []
        (swap! makeable-filter
          {nil :makeable :makeable :missing :missing :absent :absent nil})
        (on-change))
      :sx (merge {:height 28 :letterSpacing "0.02em" :mb 1.5}
                 (theme/chip-sx rgb {:selected? active?}))}]))

(defn- ingredient-filter-toggle-chip
  "Collapsed entry point for the ingredient filter: expands/collapses the chip
   bar and shows the selection count while collapsed."
  [show-filter? sel-count]
  (let [open? @show-filter?
        hot? (or open? (pos? sel-count))
        label (cond open? "Ingredients ▴"
                    (pos? sel-count) (str "Ingredients · " sel-count)
                    :else "Ingredients ▾")]
    [chip
     {:label label
      :size "small"
      :clickable true
      :on-click #(swap! show-filter? not)
      :sx (merge {:height 28 :letterSpacing "0.02em" :mb 1.5}
                 (theme/chip-sx :rose {:selected? hot?}))}]))

(defn- garnish-toggle-chip
  "Toggle for counting garnish-role ingredients in the filter; shown as a leaf
   icon next to the Ingredients chip while the filter is open. `recipes` and
   `inventory-items` are needed to prune stale selections when garnishes are
   toggled off."
  [include-garnishes? selected-ingredients open-cat recipes inventory-items]
  (let [on? @include-garnishes?]
    [chip
     {:label (r/as-element [local-florist
                            {:sx {:fontSize 16 :display "block"}}])
      :title "Include garnishes"
      :size "small"
      :clickable true
      :on-click
      (fn []
        (swap! include-garnishes? not)
        ;; Turning garnishes off: prune selections no longer reachable
        ;; without garnish lines/items so they can't silently zero the
        ;; list, and close the Garnishes category if it's open.
        (when on?
          (let [idx (matching/recipe-item-index recipes inventory-items false)
                reachable (into #{} (mapcat val) idx)]
            (swap! selected-ingredients #(into #{} (filter reachable) %))
            (swap! open-cat #(when-not (= % "garnish") %)))))
      :sx (merge {:height 28 :mb 1.5 "& .MuiChip-label" {:px 0.75}}
                 (theme/chip-sx :green
                                {:selected? on?
                                 :text "rgba(174,213,129,0.95)"}))}]))

(defn- ingredient-category-bar
  "First level of the ingredient filter: one chip per inventory category
   present in `vocab`, in inv/category-order. Clicking opens/closes that
   category's item chips; a chip shows how many of its items are selected."
  [open-cat selected-ingredients vocab]
  (let [by-cat (group-by :category vocab)
        sel @selected-ingredients
        open @open-cat]
    [box
     {:sx {:display "flex"
           :gap 0.5
           :flexWrap "wrap"
           :alignItems "center"
           :mb 1.5
           :ml 1}}
     (for [cat inv/category-order
           :when (contains? by-cat cat)]
       (let [n (count (filter #(contains? sel (:id %)) (by-cat cat)))
             open? (= open cat)
             hot? (or open? (pos? n))
             rgb chip-rgb]
         ^{:key cat}
         [chip
          {:label (str (get inv/category-labels cat cat)
                       (when (pos? n) (str " · " n)))
           :size "small"
           :clickable true
           :on-click #(swap! open-cat (fn [c] (when-not (= c cat) cat)))
           :sx (merge {:height 28 :letterSpacing "0.02em"}
                      (theme/chip-sx rgb {:selected? hot?}))}]))
     (when (seq sel)
       [button
        {:size "small"
         :sx {:ml 0.5 :minWidth 0 :px 1}
         :on-click #(reset! selected-ingredients #{})} "clear"])]))

(defn- ingredient-item-bar
  "Second level of the ingredient filter: item chips for the open category."
  [selected-ingredients items]
  (let [sel @selected-ingredients]
    [box
     {:sx {:display "flex"
           :gap 0.5
           :flexWrap "wrap"
           :alignItems "center"
           :mb 1.5
           :ml 2}}
     (for [item items]
       (let [active? (contains? sel (:id item))
             rgb chip-rgb]
         ^{:key (:id item)}
         [chip
          {:label (:name item)
           :size "small"
           :clickable true
           :on-click #(swap! selected-ingredients (fn [s]
                                                    (if (contains? s (:id item))
                                                      (disj s (:id item))
                                                      (conj s (:id item)))))
           :sx (merge {:height 28 :letterSpacing "0.02em"}
                      (theme/chip-sx rgb {:selected? active?}))}]))]))

(defn- refresh-all-bar
  "Re-resolve every recipe's spirit/ingredient links sequentially, with a live
   count naming the recipe being resolved and a stop control."
  [app-state]
  (let [{:keys [running? done total current]}
        @(r/cursor app-state [:bar :refresh-progress])]
    [box {:sx {:display "flex" :alignItems "center" :gap 0.5 :mt 2}}
     [button
      {:variant "text"
       :size "small"
       :disabled (boolean running?)
       :start-icon (when running? (r/as-element [circular-progress {:size 14}]))
       :on-click #(api/refresh-all-recipe-links app-state)
       :sx {:color "text.secondary"
            :textTransform "none"
            ;; while running the button is disabled but doubles as the
            ;; progress readout — keep it readable, not text.disabled
            "&.Mui-disabled" {:color "text.secondary"}}}
      (if running?
        (str "Refreshing… "
             done
             "/"
             total
             (when (seq current) (str " · " current)))
        "Refresh all links")]
     (when running?
       [button
        {:variant "text"
         :size "small"
         :color "error"
         :on-click
         #(swap! app-state assoc-in [:bar :refresh-progress :stop?] true)
         :sx {:textTransform "none"}} "Stop"])]))

(defn recipes-tab
  [_app-state]
  ;; Filters live in app-state, not in local atoms: following an ingredient
  ;; to another bar tab unmounts this component, and Back should return to
  ;; the same filtered list rather than the whole collection.
  (let [filter-cursor #(r/cursor _app-state [:bar :recipe-filters %])
        search-text (filter-cursor :search)
        selected-tags (filter-cursor :tags)
        selected-spirits (filter-cursor :spirits)
        selected-subspirits (filter-cursor :subspirits)
        selected-ingredients (filter-cursor :ingredients)
        include-garnishes? (filter-cursor :include-garnishes?)
        show-ingredient-filter? (filter-cursor :show-ingredient-filter?)
        show-filters? (filter-cursor :show-filters?)
        open-ingredient-cat (filter-cursor :open-ingredient-cat)
        makeable-filter (filter-cursor :makeable)]
    (fn [app-state]
      (let [bar @(r/cursor app-state [:bar])
            recipes (:recipes bar)
            spirits (:spirits bar)
            inventory-items (:inventory-items bar)
            show-form? (:show-recipe-form? bar)
            editing-id (:editing-recipe-id bar)
            viewing-id (:viewing-recipe-id bar)
            term (normalize-search-term @search-text)
            all-tags (->> recipes
                          (mapcat :tags)
                          (remove str/blank?)
                          distinct
                          sort
                          vec)
            present-spirits
            (into #{} (mapcat matching/recipe-spirit-cats) recipes)
            present-subpairs
            (into #{} (mapcat matching/recipe-subpairs) recipes)
            sel @selected-tags
            sel-spirits @selected-spirits
            sel-subspirits @selected-subspirits
            sel-ingredients @selected-ingredients
            item-index (matching/recipe-item-index recipes
                                                   inventory-items
                                                   @include-garnishes?)
            used-item-ids (into #{} (mapcat val) item-index)
            cat-order
            (into {} (map-indexed (fn [i c] [c i])) inv/category-order)
            ingredient-vocab
            (->> inventory-items
                 (filter #(used-item-ids (:id %)))
                 (sort-by (fn [item] [(get cat-order (:category item) 99)
                                      (normalize-text (:name item))])))
            mk @makeable-filter
            absent-by-id (when (= mk :absent)
                           (into {}
                                 (map (juxt :id
                                            #(:absent
                                              (matching/recipe-match-report
                                               %
                                               spirits
                                               inventory-items))))
                                 recipes))
            ;; Stocking an open recipe's last ingredient shouldn't make it
            ;; vanish from under you, so it stays whatever the chip says.
            viewing? #(= (:id %) viewing-id)
            filtered
            (cond->> recipes
              (seq term) (filter #(str/includes? (normalize-text
                                                  (recipe-search-text %))
                                                 term))
              (seq sel) (filter #(every? (set (:tags %)) sel))
              (seq sel-spirits) (filter #(some (matching/recipe-spirit-cats %)
                                               sel-spirits))
              (seq sel-subspirits)
              (filter #(some (matching/recipe-spirit-subcats %) sel-subspirits))
              (seq sel-ingredients)
              (filter #(every? (get item-index (:id %) #{}) sel-ingredients))
              (= mk :makeable)
              (filter #(or
                        (viewing? %)
                        (matching/recipe-makeable? % spirits inventory-items)))
              (= mk :missing) (filter #(or (viewing? %)
                                           (not (matching/recipe-makeable?
                                                 %
                                                 spirits
                                                 inventory-items))))
              (= mk :absent) (filter #(or (viewing? %)
                                          (seq (get absent-by-id (:id %)))))
              :always (sort-by (juxt #(if (:rating %) 0 1)
                                     #(- (or (:rating %) 0)))))]
        [box (when show-form? [recipe-form app-state])
         (when (and (seq recipes) (not show-form?))
           [:<>
            [search-text-field
             {:search-atom search-text :label "Search recipes"}]
            [box {:sx {:display "flex" :gap 0.75 :flexWrap "wrap"}}
             (when (or (seq present-spirits) (seq all-tags))
               [box {:sx {:mb 1.5}}
                [filters-toggle-chip show-filters?
                 (+ (count sel-spirits) (count sel-subspirits) (count sel))]])
             [makeable-filter-chip makeable-filter
              ;; An open recipe is kept in the list below, so close it
              ;; here: it may not be what the new filter asks for. A recipe
              ;; being edited stays, with its unsaved text.
              #(when (and viewing-id (not editing-id)) (nav/close-bar-recipe!))]
             (when (seq ingredient-vocab)
               [ingredient-filter-toggle-chip show-ingredient-filter?
                (count sel-ingredients)])
             (when (and @show-ingredient-filter? (seq ingredient-vocab))
               [garnish-toggle-chip include-garnishes? selected-ingredients
                open-ingredient-cat recipes inventory-items])]
            (when (and @show-ingredient-filter? (seq ingredient-vocab))
              [ingredient-category-bar open-ingredient-cat selected-ingredients
               ingredient-vocab])
            (when @show-ingredient-filter?
              (let [items (filter #(= (:category %) @open-ingredient-cat)
                                  ingredient-vocab)]
                (when (seq items)
                  [ingredient-item-bar selected-ingredients items])))
            (if @show-filters?
              [:<>
               (when (seq present-spirits)
                 [category-filter-bar selected-spirits present-spirits])
               (when (seq sel-spirits)
                 (let [sub (filter #(contains? sel-spirits (:cat %))
                                   present-subpairs)]
                   (when (seq sub)
                     [subcategory-filter-bar selected-subspirits sub])))
               (when (seq all-tags) [tag-filter-bar selected-tags all-tags])]
              [active-filter-chips
               (concat (for [c (filter sel-spirits common/spirit-categories)]
                         {:key (str "c-" c)
                          :label (get category-labels c c)
                          :on-remove #(swap! selected-spirits disj c)})
                       (for [sc (sort sel-subspirits)]
                         {:key (str "s-" sc)
                          :label sc
                          :on-remove #(swap! selected-subspirits disj sc)})
                       (for [t (sort sel)]
                         {:key (str "t-" t)
                          :label t
                          :on-remove #(swap! selected-tags disj t)}))])])
         (if (empty? recipes)
           [empty-state "No recipes yet. Save your first cocktail!"]
           (for [recipe filtered]
             (with-meta
               (cond (= (:id recipe) editing-id) [recipe-form app-state]
                     (= (:id recipe) viewing-id) [recipe-display app-state
                                                  recipe]
                     :else [recipe-card recipe (get absent-by-id (:id recipe))])
               {:key (:id recipe)})))
         (when (and (seq recipes) (not show-form?))
           [refresh-all-bar app-state])]))))

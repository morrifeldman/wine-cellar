(ns wine-cellar.views.bar.matching
  "Pure matching logic shared between the Spirits and Recipes tabs: mapping
   cocktail ingredients to the spirit taxonomy, finding owned bottles for a
   recipe's spirit requirements, and computing whether a recipe is makeable
   from the current bar inventory. A spirit requirement lives on its
   ingredient line as :spirit {:category :subcategory :spirit_id} — the
   line↔requirement link is structural, not positional. Leaf namespace —
   requires only clojure.string, shared constants, and the text-normalization
   helper, so both spirits.cljs and recipes.cljs can use it without a
   circular dependency."
  (:require [clojure.string :as str]
            [wine-cellar.common :as common]
            [wine-cellar.recipe-wine :as recipe-wine]
            [wine-cellar.utils.filters :refer [normalize-text]]))

;; Map a cocktail ingredient to a Spirits-tab category (reuses that taxonomy so
;; the recipe spirit filter shares chip styling with the Spirits tab). Ordered;
;; first matching bucket wins.
(def ^:private spirit-aliases
  [["gin" ["gin"]] ["whiskey" ["whiskey" "whisky" "bourbon" "rye" "scotch"]]
   ["rum" ["rum" "rhum" "cachaca" "cachaça"]] ["tequila" ["tequila"]]
   ["mezcal" ["mezcal"]] ["vodka" ["vodka"]]
   ["brandy" ["brandy" "cognac" "armagnac" "calvados" "applejack" "pisco"]]
   ;; Catch-all for less common spirituous bases (kept last so the specific
   ;; spirits above win). Maps to the Spirits-tab "other" category.
   ["other"
    ["shochu" "soju" "sake" "aquavit" "akvavit" "absinthe" "pastis" "baijiu"
     "arak" "raki" "ouzo"]]])

(defn same-category?
  "Case-insensitive spirit-category equality. Spirits store categories lowercase
  (\"gin\"), but specs may capitalize them (\"Gin\", from the AI's capitalized
  bar context), so raw = would never match category-only specs."
  [a b]
  (and a b (= (str/lower-case a) (str/lower-case b))))

(defn same-subcategory?
  "Case- and whitespace-insensitive subcategory equality. Specs come from the
  AI and can drift in capitalization from the spirits taxonomy; a drifted
  string must not demote an owned bottle of the exact style."
  [a b]
  (and a b (= (str/lower-case (str/trim a)) (str/lower-case (str/trim b)))))

(defn ingredient-spirit-category
  "Canonical spirit category for an ingredient name, or nil. Word-boundary
  matched so e.g. \"gin\" does not match \"ginger\"."
  [name]
  (when name
    (let [lc (str/lower-case name)]
      (some (fn [[category aliases]]
              (when (some #(re-find (re-pattern (str "\\b" % "\\b")) lc)
                          aliases)
                category))
            spirit-aliases))))

(defn- recipe-spirit-categories
  "Set of spirit categories present in a recipe's ingredients."
  [r]
  (into #{} (keep (comp ingredient-spirit-category :name)) (:ingredients r)))

(defn recipe-spirit-specs
  "Spirit specs ({:category :subcategory :spirit_id}) embedded on a recipe's
  ingredient lines."
  [r]
  (into [] (keep :spirit) (:ingredients r)))

(defn recipe-spirit-cats
  "Spirit categories for a recipe: from embedded :spirit specs when present,
  otherwise the ingredient-name heuristic (manual/pre-backfill recipes)."
  [r]
  (let [specs (recipe-spirit-specs r)]
    (if (seq specs)
      (into #{} (keep :category) specs)
      (recipe-spirit-categories r))))

(defn recipe-spirit-subcats
  "Set of subcategory strings from a recipe's embedded spirit specs."
  [r]
  (into #{} (keep :subcategory) (recipe-spirit-specs r)))

(defn recipe-subpairs
  "{:subcat :cat} pairs from a recipe's embedded spirit specs (subcategory
  only)."
  [r]
  (into []
        (comp (filter :subcategory)
              (map (fn [p] {:subcat (:subcategory p) :cat (:category p)})))
        (recipe-spirit-specs r)))

;; Grab-bag categories whose bottles are NOT interchangeable — for these, a
;; spirit spec must match the exact subcategory or precise bottle; owning
;; some other member of the category does not satisfy it.
(def ^:private specific-categories common/grab-bag-spirit-categories)

(defn- spec-covers?
  "True when a spirit fits a spec by category (and subcategory when the spec
   names one). For specific-categories, bottles aren't interchangeable, so a
   subcategory-less spec covers nothing."
  [{:keys [category subcategory]} spirit]
  (and (same-category? (:category spirit) category)
       (if (str/blank? subcategory)
         (not (specific-categories (str/lower-case category)))
         (same-subcategory? (:subcategory spirit) subcategory))))

(defn name-matches?
  "True when the inventory item name appears as a whole-word substring of the
   ingredient name (both accent-normalized and lowercased), so item \"lime
   juice\" matches ingredient \"fresh lime juice\"."
  [item-name ingredient-name]
  (let [item (or (normalize-text item-name) "")
        ing (or (normalize-text ingredient-name) "")]
    (and (seq item)
         (boolean (re-find (re-pattern (str "\\b"
                                            (str/replace item
                                                         #"[.*+?^${}()|\[\]\\]"
                                                         "\\\\$0")
                                            "\\b"))
                           ing)))))

(defn- named-bottle
  "The spirit a recipe line links by :spirit_id, or nil. When that entry has
   since been deleted, a spirit whose name the line spells out stands in, so
   adding the bottle again is enough to reconnect it."
  [spirits {:keys [name] {:keys [spirit_id]} :spirit}]
  (when spirit_id
    (or (some #(when (= (:id %) spirit_id) %) spirits)
        (some #(when (name-matches? (:name %) name) %) spirits))))

(defn- in-stock? [spirit] (pos? (or (:quantity spirit) 1)))

(defn bottles-for-line
  "Bottles for a recipe line's spirit spec, in precedence tiers:
   :exact = the one bottle the line names (the precise product link, surfaced
            even when out of stock so the link is never hidden);
   :sub   = owned (quantity>0) bottles the spec covers by category.
   No cross-subcategory substitutes are offered: subcategories are often
   different ingredients that share a category (sweet vs dry vermouth), not
   interchangeable styles — the category chip is the browse-and-judge path.
   When the line names a specific bottle, only that bottle is returned, and
   nothing when it has no entry. When no specific bottle is named, the
   category/subcategory IS the spec."
  [spirits {:keys [spirit] :as line}]
  (if (:spirit_id spirit)
    {:exact (into [] (keep identity) [(named-bottle spirits line)]) :sub []}
    {:exact []
     :sub (filterv #(and (spec-covers? spirit %) (in-stock? %)) spirits)}))

;; --- Makeability ("can I make this?") ---

(defn recipe-item-index
  "Map recipe-id → set of inventory-item ids the recipe uses, for the
   ingredient filter. Prefers a line's precise :inventory_item_ids links,
   falling back to a name-matches?-style whole-word scan for un-linked lines.
   When include-garnishes? is false, garnish-role lines (:garnish flag) are
   skipped and garnish-category items are excluded."
  [recipes inventory-items include-garnishes?]
  (let [items (if include-garnishes?
                inventory-items
                (remove #(= "garnish" (:category %)) inventory-items))
        item-ids (into #{} (map :id) items)
        ;; Precompile one whole-word regex per item so the fallback scan
        ;; doesn't rebuild patterns per line×item.
        matchers
        (into []
              (keep (fn [{:keys [id name]}]
                      (let [n (or (normalize-text name) "")]
                        (when (seq n)
                          [id
                           (re-pattern
                            (str "\\b"
                                 (str/replace n #"[.*+?^${}()|\[\]\\]" "\\\\$0")
                                 "\\b"))]))))
              items)
        line-ids (fn [{:keys [name garnish inventory_item_ids]}]
                   (when (or include-garnishes? (not garnish))
                     (if (seq inventory_item_ids)
                       (filter item-ids inventory_item_ids)
                       (let [n (or (normalize-text name) "")]
                         (when (seq n)
                           (keep (fn [[id re]] (when (re-find re n) id))
                                 matchers))))))]
    (into {}
          (map (juxt :id
                     (fn [r] (into #{} (mapcat line-ids) (:ingredients r)))))
          recipes)))

(defn- stock-status
  "Status of a line given every entry that would serve it: :have when any is on
   hand, :missing when all have run out, :absent when there are none."
  [on-hand? entries]
  (cond (empty? entries) :absent
        (some on-hand? entries) :have
        :else :missing))

(defn- spirit-line-status
  [spirits {:keys [spirit] :as line}]
  (stock-status in-stock?
                (if (:spirit_id spirit)
                  (:exact (bottles-for-line spirits line))
                  (filter #(spec-covers? spirit %) spirits))))

(defn- inventory-line-status
  "Status of a line with no spirit spec. Spirit-named ingredients reflect
   whether any owned bottle of that category is on hand."
  [spirits inventory-items {:keys [name garnish inventory_item_ids]}]
  (let [id-set (set inventory_item_ids)
        category (ingredient-spirit-category name)
        ;; Prefer the precise id links (they survive renames and fuzzy
        ;; wording); one linked item on hand is enough. Fall back to the
        ;; name scan for un-linked ingredients and for links whose items
        ;; have all been deleted.
        items (delay (or (seq (filter #(id-set (:id %)) inventory-items))
                         (take 1
                               (filter #(name-matches? (:name %) name)
                                       inventory-items))))
        status (cond (str/blank? name) :have
                     category (stock-status in-stock?
                                            (filter #(= (:category %) category)
                                                    spirits))
                     :else (stock-status :have_it @items))
        ;; Recipe-side garnish role: a missing garnish never blocks, no
        ;; matter how the linked inventory item is categorized (a lemon
        ;; twist links to the "fruit" lemon, not a "garnish" item).
        garnish? (or garnish
                     (and (= status :missing)
                          (not category)
                          (every? #(= "garnish" (:category %)) @items)))]
    (if garnish?
      (get {:missing :missing-garnish :absent :absent-garnish} status status)
      status)))

(defn ingredient-status
  "Per-line status for a recipe ingredient, for display marks:
   :have            — on hand;
   :missing         — has an entry in the bar, but it's out of stock;
   :absent          — has no entry in the bar at all;
   :missing-garnish, :absent-garnish — the same for a garnish, which never
                      blocks;
   :wine            — wine with no bottle on hand in the bar. It comes from the
                      cellar, and opening one is a judgement call rather than
                      a stock question, so it never blocks either."
  [spirits inventory-items line]
  (let [status (if (:spirit line)
                 (spirit-line-status spirits line)
                 (inventory-line-status spirits inventory-items line))]
    (if (and (not= status :have) (recipe-wine/wine-ingredient (:name line)))
      :wine
      status)))

(defn- spec-label
  "Display label for a line's requirement: the line's own wording, unless that
  is blank or only names the category (\"tequila\") — then the style the spec
  asks for is spelled out (\"Reposado tequila\"), since that's what to buy."
  [{:keys [name] {:keys [category subcategory]} :spirit}]
  (cond (not (or (str/blank? name) (same-category? (str/trim name) category)))
        name
        (str/blank? subcategory) (or category name)
        (or (nil? category)
            (str/includes? (str/lower-case subcategory)
                           (str/lower-case category))
            (specific-categories (str/lower-case category)))
        subcategory
        :else (str subcategory " " category)))

(defn recipe-match-report
  "Makeability report for a recipe given current inventory:
   {:makeable? bool
    :missing [labels]            — out of stock
    :absent [labels]             — no entry in the bar at all
    :missing-garnishes [labels]  — either of those; soft, never blocks
    :ingredient-status {name→status}}."
  [recipe spirits inventory-items]
  (let [pairs (mapv (juxt identity
                          #(ingredient-status spirits inventory-items %))
                    (:ingredients recipe))
        ;; Spirits first: they're what decides whether a drink is worth
        ;; shopping for.
        ordered (sort-by #(if (:spirit (first %)) 0 1) pairs)
        labels (fn [statuses]
                 (into []
                       (comp (filter (comp statuses second))
                             (map (comp spec-label first))
                             (remove str/blank?)
                             (distinct))
                       ordered))
        missing (labels #{:missing})
        absent (labels #{:absent})]
    {:makeable? (and (empty? missing) (empty? absent))
     :missing missing
     :absent absent
     :missing-garnishes (labels #{:missing-garnish :absent-garnish})
     :ingredient-status
     (into {} (map (fn [[ing status]] [(:name ing) status])) pairs)}))

(defn recipe-makeable?
  "Thin predicate over recipe-match-report for the Makeable list filter."
  [recipe spirits inventory-items]
  (:makeable? (recipe-match-report recipe spirits inventory-items)))

(defn recipe-matches-spirit?
  "True when any of the recipe's spirit specs would pour this spirit — the
   reverse of bottles-for-line. A spec naming a specific bottle matches only
   that bottle, so a Cynar recipe doesn't claim every amaro. Out-of-stock
   bottles still match: the recipe calls for them even if you can't pour."
  [recipe spirit spirits]
  (boolean (some (fn [{spec :spirit :as line}]
                   (cond (nil? spec) false
                         (:spirit_id spec) (= (:id spirit)
                                              (:id (named-bottle spirits line)))
                         :else (spec-covers? spec spirit)))
                 (:ingredients recipe))))

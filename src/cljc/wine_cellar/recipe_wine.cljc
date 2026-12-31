(ns wine-cellar.recipe-wine
  "Recognising the recipe ingredients that are wine, which lives in the cellar
   and not in the bar, and which cellar styles would serve."
  (:require [clojure.string :as str]))

(defn- simplify
  "Lowercased, without accents. Only the accent tells rosé from the flower, so
   rosé is spelled out as wine first."
  [text]
  (-> (str/lower-case text)
      (str/replace "rosé" "rose wine")
      (str/replace #"[éèê]" "e")
      (str/replace "ü" "u")
      (str/replace "ñ" "n")))

(def ^:private not-wine
  "Words that make an ingredient something else, whatever wine it names: a
   sherry vinegar, a red wine syrup, a port cask bourbon, sparkling water."
  (re-pattern
   (str "\\b(vinegar|syrup|cordial|reduction|shrub|jam|jelly|sugar|salt|juice"
        "|grapes?|olives?|tea|soda|tonic|water|lemonade|cider|beer|ale|ipa"
        "|non-alcoholic|bitters|liqueur|vermouth|aperitif|casks?|barrels?"
        "|finish(ed)?|(ginger|rice|plum|barley|palm) wine"
        "|whiske?y|bourbon|rye|scotch|rum|brandy|cognac|grappa|pisco|gin"
        "|vodka|tequila|mezcal)\\b")))

(def ^:private wines
  "Pattern → cellar styles, first match wins. No styles means any will do."
  [[#"\blambrusco\b|\bsparkling (red|shiraz)\b" ["Red Sparkling"]]
   [#"\brose\b.*\b(champagne|prosecco|cava|cremant|sparkling|brut)\b"
    ["Rosé Sparkling"]]
   [#"\b(champagne|prosecco|cava|cremant|sparkling|brut)\b.*\brose\b"
    ["Rosé Sparkling"]]
   [#"\b(champagne|prosecco|cava|cremant|sekt|franciacorta|spumante|asti|brut|pet[- ]?nat)\b"
    ["Sparkling"]] [#"\bsparkling (\w+ )?(wine|white)\b" ["Sparkling"]]
   [#"\b(port|sherry|madeira|marsala|fino|manzanilla|amontillado|oloroso|palo cortado|pedro ximenez|fortified wine)\b"
    ["Fortified"]]
   [#"\b(sauternes|tokaji?|ice ?wine|eiswein|vin santo|dessert wine|late harvest)\b"
    ["Dessert"]] [#"\borange wine\b|\bskin[- ]contact\b" ["Orange"]]
   [#"\brose wine\b" ["Rosé"]]
   [#"\b(red wine|cabernet|merlot|malbec|pinot noir|syrah|shiraz|zinfandel|tempranillo|sangiovese|grenache|gamay|beaujolais|chianti|rioja|claret)\b"
    ["Red"]]
   [#"\b(white wine|chardonnay|sauvignon blanc|riesling|pinot gri(gio|s)|gewurztraminer|gruner veltliner|albarino|chenin blanc|moscato|chablis|muscadet|vinho verde)\b"
    ["White"]] [#"\bwine\b" []]])

(defn wine-ingredient
  "{:label :styles} when an ingredient name calls for wine, else nil. Naming
   an alternative (\"prosecco or soda water\") still counts."
  [ingredient-name]
  (when ingredient-name
    (some (fn [option]
            (when-not (re-find not-wine option)
              (some (fn [[pattern styles]]
                      (when (re-find pattern option)
                        {:label (or (first styles) "Wine") :styles styles}))
                    wines)))
          (str/split (simplify ingredient-name) #"\bor\b"))))

(defn cellar-count
  "Bottles in the cellar that would serve a wine-ingredient."
  [wines {:keys [styles]}]
  (transduce (comp (filter #(or (empty? styles) (some #{(:style %)} styles)))
                   (map #(max 0 (or (:quantity %) 0))))
             +
             0
             wines))

(ns wine-cellar.common
  (:require [clojure.string :as str]))

(def ai-providers #{:anthropic :openai :gemini})

(def ^:private provider-capabilities
  "What sets providers apart beyond the shared tasks. :effort is a reasoning
   effort setting; :web-fetch opens a pasted URL on the provider's side."
  {:anthropic #{:effort :web-fetch} :openai #{} :gemini #{}})

(defn provider-supports?
  [provider capability]
  (contains? (get provider-capabilities provider) capability))

(def ai-effort-levels
  "Claude's thinking-effort settings, from quickest to most thorough."
  ["low" "medium" "high" "xhigh" "max"])

(defn provider-label
  "Get display label for provider"
  [provider]
  (case provider
    :openai "OpenAI"
    :anthropic "Anthropic"
    :gemini "Gemini"
    nil "..."))

(def label-thumbnail-size
  "Longest side, in pixels, of the label thumbnail the wine list shows. The card
   stretches it down the whole card, which on a phone is several hundred device
   pixels tall, so anything much smaller turns to mush."
  480)

(def spirit-categories
  "Canonical spirit category list, shared by the bar UI, the recipe
   extraction tool schema, and the spirit label analysis prompt."
  ["whiskey" "gin" "rum" "vodka" "tequila" "mezcal" "brandy" "liqueur"
   "vermouth" "other"])

(def bar-inventory-categories
  "Shelves for mixers and garnishes in the bar inventory, in display order. A
   different vocabulary from spirit-categories."
  ["fruit" "juice" "soda" "syrup" "bitters" "garnish" "other"])

(def grab-bag-spirit-categories
  "Spirit categories whose bottles are NOT interchangeable (Campari ≠ triple
   sec ≠ Chartreuse; absinthe ≠ aquavit). A spirit spec in one of these is
   only satisfiable when it names a subcategory or a specific bottle — see
   wine-cellar.views.bar.matching/bottles-for-spec, and the merge guard in
   wine-cellar.handlers/merge-recipe-links that discards specs violating
   this."
  #{"liqueur" "other"})

(def wine-styles
  #{"Red" "White" "Rosé" "Sparkling" "Rosé Sparkling" "Red Sparkling"
    "Fortified" "Orange" "Dessert"})

(def ^:private default-style-key "red")

(def ^:private style-metadata
  {"red" {:canonical "Red"
          :palette :red
          :wset-style "RED"
          :default-color :garnet
          :default-intensity :medium}
   "white" {:canonical "White"
            :palette :white
            :wset-style "WHITE"
            :default-color :amber
            :default-intensity :medium}
   "rosé" {:canonical "Rosé"
           :palette :rose
           :wset-style "ROSE"
           :default-color :copper
           :default-intensity :medium}
   "rose" {:canonical "Rosé"
           :palette :rose
           :wset-style "ROSE"
           :default-color :copper
           :default-intensity :medium}
   "sparkling" {:canonical "Sparkling"
                :palette :white
                :wset-style "SPARKLING"
                :default-color :amber
                :default-intensity :medium}
   "red sparkling" {:canonical "Red Sparkling"
                    :palette :red
                    :wset-style "SPARKLING"
                    :default-color :garnet
                    :default-intensity :medium}
   "rosé sparkling" {:canonical "Rosé Sparkling"
                     :palette :rose
                     :wset-style "SPARKLING"
                     :default-color :copper
                     :default-intensity :medium}
   "rose sparkling" {:canonical "Rosé Sparkling"
                     :palette :rose
                     :wset-style "SPARKLING"
                     :default-color :copper
                     :default-intensity :medium}
   "fortified" {:canonical "Fortified"
                :palette :red
                :wset-style "FORTIFIED"
                :default-color :garnet
                :default-intensity :medium}
   "orange" {:canonical "Orange"
             :palette :white
             :wset-style "WHITE"
             :default-color :amber
             :default-intensity :medium}
   "dessert" {:canonical "Dessert"
              :palette :white
              :wset-style "WHITE"
              :default-color :amber
              :default-intensity :medium}})

(defn normalize-style-key
  "Normalize a wine style string for lookup."
  [style]
  (when style
    (-> style
        str/trim
        str/lower-case
        (str/replace #"\s+" " "))))

(defn humanize-key
  "Convert a keyword or string key into a human-readable Title Case string.
   e.g. :total-acidity -> \"Total Acidity\""
  [k]
  (-> (name k)
      (str/replace #"[-_]" " ")
      (str/replace #"\b\w" str/upper-case)))

(defn style->info
  "Return metadata for a wine style, including canonical label, palette category, default color and WSET style code. Falls back to red when style is unknown."
  [style]
  (let [style-key (normalize-style-key style)
        info (or (get style-metadata style-key)
                 (get style-metadata default-style-key))]
    (if info
      (cond-> info
        (and (not (get style-metadata style-key)) style)
        (assoc :canonical (or style (:canonical info))))
      (get style-metadata default-style-key))))

(def wine-designations
  #{"Joven" "Crianza" "Reserva" "Gran Reserva" "Roble" ; Spain
    "Riserva" "Gran Selezione" "Classico" "Superiore" ; Italy
    "Reserve" "Estate" "Single Vineyard" ; USA/New World
    "Vieilles Vignes" "Cuvée" "Prestige" ; France
    "Kabinett" "Spätlese" "Auslese" "Beerenauslese" "Trockenbeerenauslese"
    "Eiswein" "Grosses Gewächs" ; Germany
    "Smaragd" "Federspiel" "Steinfeder" ; Austria (Wachau)
   })

(def field-descriptions
  {:region
   "The major wine area. For Old World: Bordeaux, Tuscany, Rioja. For US: Napa Valley, Sonoma County, Willamette Valley (NOT 'California' unless generic)."
   :appellation
   "The specific legal place name (AOC/AVA). If no sub-appellation exists, repeat the Region. Leave empty for wines with no geographic indication (e.g., Vin de France, Vino da Tavola)."
   :appellation_tier "The regulatory status acronym (e.g., AOC, DOCG, AVA, GI)."
   :classification
   "The quality rank of the site/estate (e.g., Grand Cru, Premier Cru). NOT for regulatory tiers."
   :designation
   "Terms describing aging, ripeness, or style (e.g., Riserva, Crianza, Spätlese)."
   :vineyard "The specific vineyard name (e.g., To Kalon, Les Clos)."})

(def appellation-tiers
  #{;; France
    "AOC" "AOP" "IGP" "Vin de France"
    ;; Italy
    "DOCG" "DOC" "IGT" "Vino da Tavola"
    ;; Spain
    "DOCa" "DO" "Vino de Pago" "Vino de la Tierra" "DOQ"
    ;; USA
    "AVA"
    ;; Germany / Austria
    "Prädikatswein" "Qualitätswein" "Landwein" "DAC"
    ;; Portugal
    "DOP" "IG"
    ;; New World
    "GI" "VQA" "WO"
    ;; General EU
    "PDO" "PGI"})

(def appellation-tier-names
  {"AOC" "Appellation d'Origine Contrôlée"
   "AOP" "Appellation d'Origine Protégée"
   "IGP" "Indication Géographique Protégée"
   "DOCG" "Denominazione di Origine Controllata e Garantita"
   "DOC" "Denominazione di Origine Controllata"
   "IGT" "Indicazione Geografica Tipica"
   "DOCa" "Denominación de Origen Calificada"
   "DO" "Denominación de Origen"
   "DOQ" "Denominació d'Origen Qualificada"
   "AVA" "American Viticultural Area"
   "DAC" "Districtus Austriae Controllatus"
   "DOP" "Denominação de Origem Protegida"
   "IG" "Indicação Geográfica"
   "GI" "Geographical Indication"
   "VQA" "Vintners Quality Alliance"
   "WO" "Wine of Origin"
   "PDO" "Protected Designation of Origin"
   "PGI" "Protected Geographical Indication"})

(defn get-appellation-tier-name
  "Get the full name for an appellation tier acronym."
  [tier]
  (get appellation-tier-names tier tier))



(def bottle-formats
  ["Standard (750ml)" "Half Bottle (375ml)" "Magnum (1.5L)" "Split (187.5ml)"
   "Jeroboam (3L)" "Double Magnum (3L)" "Imperial (6L)" "Salmanazar (9L)"
   "Balthazar (12L)" "Nebuchadnezzar (15L)"])

(def ^:private ml-per-oz 29.5735)

(defn bottle-format->oz
  "Parse bottle volume from a bottle-format string like \"Standard (750ml)\" or
  \"Magnum (1.5L)\" and return oz. Defaults to 25.36 (standard 750ml) when
  format is nil or unparseable."
  [bottle-format]
  (let [s (or bottle-format "")
        m (re-find #"(?i)\((\d+(?:\.\d+)?)\s*(ml|l)\)" s)]
    (if m
      (let [[_ n unit] m
            ml (* (#?(:clj Double/parseDouble
                      :cljs js/parseFloat)
                   n)
                  (if (= (str/lower-case unit) "l") 1000 1))]
        (/ ml ml-per-oz))
      (/ 750 ml-per-oz))))

(def closure-type-options
  ["Natural cork" "Technical cork" "Micro-agglomerated cork" "Colmated cork"
   "Agglomerated cork" "Cork (unspecified)" "Screw cap"
   "Synthetic cork (extruded)" "Synthetic cork (molded)" "Glass stopper"
   "Crown cap" "T-top" "Zork" "Other/Unknown"])

(def closure-types (set closure-type-options))

;; Numeric ranges, inclusive. The backend specs, the schema CHECKs and the
;; frontend forms all read these, so a rule changes in one place.
(defn current-year
  []
  #?(:clj (.getValue (java.time.Year/now))
     :cljs (.getFullYear (js/Date.))))

(def earliest-vintage 1800)
(def rating-range [1 100])
(def recipe-rating-range [1 10])
(def tasting-year-range [1800 2100])
(def alcohol-range [0 100])
(def dosage-range [0 200])
(def earliest-disgorgement 1900)

(defn in-range? [[lo hi] n] (and (number? n) (<= lo n hi)))

(defn vintage-error
  "nil when year is a plausible vintage (or nil, for NV), else why not."
  [year]
  (cond (nil? year) nil
        (not (and (number? year)
                  (== year
                      (#?(:clj Math/floor
                          :cljs js/Math.floor)
                       year))))
        "Vintage must be a valid year or NV"
        (< year earliest-vintage)
        (str "Vintage must be " earliest-vintage " or later")
        (> year (current-year)) "Vintage cannot be in the future"))

(defn tasting-window-error
  "nil when the drinking window is sound, else why not. Either end may be
  open."
  [from until]
  (let [[lo hi] tasting-year-range
        year-error
        (fn [y]
          (when (and (some? y) (not (in-range? tasting-year-range y)))
            (str "Drinking window years must be between " lo " and " hi)))]
    (or (year-error from)
        (year-error until)
        (when (and from until (> from until))
          "Drink from year must be less than or equal to drink until year"))))

;; Location validation
(defn valid-location?
  [location]
  (or (nil? location)
      (and (string? location) (re-matches #"^[A-Z]\d+$" location))))

(def format-location-error
  "Location must be an uppercase letter followed by a number (e.g., A1, B2, C10) or empty for restaurants/tastings")

;; WSET Level 3 Lexicon
(def wset-lexicon
  {:primary
   {:floral ["ACACIA" "HONEYSUCKLE" "CHAMOMILE" "ELDERFLOWER" "GERANIUM"
             "BLOSSOM" "ROSE" "VIOLET"]
    :green-fruit ["APPLE" "GOOSEBERRY" "PEAR" "PEAR DROP" "QUINCE" "GRAPE"]
    :citrus-fruit ["GRAPEFRUIT" "LEMON" "LIME (JUICE OR ZEST?)" "ORANGE PEEL"
                   "LEMON PEEL"]
    :stone-fruit ["PEACH" "APRICOT" "NECTARINE"]
    :tropical-fruit ["BANANA" "LYCHEE" "MANGO" "MELON" "PASSION FRUIT"
                     "PINEAPPLE"]
    :red-fruit ["REDCURRANT" "CRANBERRY" "RASPBERRY" "STRAWBERRY" "RED CHERRY"
                "RED PLUM"]
    :black-fruit ["BLACKCURRANT" "BLACKBERRY" "BRAMBLE" "BLUEBERRY"
                  "BLACK CHERRY" "BLACK PLUM"]
    :dried-cooked-fruit ["FIG" "PRUNE" "RAISIN" "SULTANA" "KIRSCH" "JAMMINESS"
                         "BAKED/STEWED FRUITS" "PRESERVED FRUITS"]
    :herbaceous ["GREEN BELL PEPPER (CAPSICUM)" "GRASS" "TOMATO LEAF"
                 "ASPARAGUS" "BLACKCURRANT LEAF"]
    :herbal ["EUCALYPTUS" "MINT" "MEDICINAL" "LAVENDER" "FENNEL" "DILL"]
    :pungent-spice ["BLACK/WHITE PEPPER" "LIQUORICE"]
    :other ["FLINT" "WET STONES" "WET WOOL"]}
   :secondary
   {:yeast ["BISCUIT" "BREAD" "TOAST" "PASTRY" "BRIOCHE" "BREAD DOUGH" "CHEESE"]
    :mlf ["BUTTER" "CHEESE" "CREAM"]
    :oak ["VANILLA" "CLOVES" "NUTMEG" "COCONUT" "BUTTERSCOTCH" "TOAST" "CEDAR"
          "CHARRED WOOD" "SMOKE" "CHOCOLATE" "COFFEE" "RESINOUS"]}
   :tertiary
   {:deliberate-oxidation ["ALMOND" "MARZIPAN" "HAZELNUT" "WALNUT" "CHOCOLATE"
                           "COFFEE" "TOFFEE" "CARAMEL"]
    :fruit-development ["DRIED APRICOT" "MARMALADE" "DRIED APPLE" "DRIED BANANA"
                        "FIG" "PRUNE" "TAR" "DRIED BLACKBERRY" "DRIED CRANBERRY"
                        "COOKED BLACKBERRY" "COOKED RED PLUM"]
    :bottle-age ["PETROL" "KEROSENE" "CINNAMON" "GINGER" "NUTMEG" "TOAST"
                 "NUTTY" "MUSHROOM" "HAY" "HONEY" "LEATHER" "EARTH"
                 "FOREST FLOOR" "MUSHROOM" "GAME" "TOBACCO" "TAR" "SMOKE"]}
   ;; WSET Level 3 Enums - using ALL CAPS for controlled vocabulary
   :enums
   {:wine-styles ["WHITE" "ROSE" "RED" "SPARKLING" "FORTIFIED"]
    :clarity ["CLEAR" "HAZY"]
    :nose-intensity ["LIGHT" "MEDIUM-" "MEDIUM" "MEDIUM+" "PRONOUNCED"]
    :development ["YOUTHFUL" "DEVELOPING" "FULLY DEVELOPED"
                  "TIRED/PAST ITS BEST"]
    :condition ["CLEAN" "UNCLEAN"]
    :sweetness ["DRY" "OFF-DRY" "MEDIUM-DRY" "MEDIUM-SWEET" "SWEET" "LUSCIOUS"]
    :acidity ["LOW" "MEDIUM-" "MEDIUM" "MEDIUM+" "HIGH"]
    :tannin ["LOW" "MEDIUM-" "MEDIUM" "MEDIUM+" "HIGH"]
    :alcohol ["LOW" "MEDIUM-" "MEDIUM" "MEDIUM+" "HIGH"]
    :body ["LIGHT" "MEDIUM-" "MEDIUM" "MEDIUM+" "FULL"]
    :mousse ["DELICATE" "CREAMY" "AGGRESSIVE"]
    :flavour-intensity ["LIGHT" "MEDIUM-" "MEDIUM" "MEDIUM+" "PRONOUNCED"]
    :finish ["SHORT" "MEDIUM-" "MEDIUM" "MEDIUM+" "LONG"]
    :quality-level ["FAULTY" "POOR" "ACCEPTABLE" "GOOD" "VERY GOOD"
                    "OUTSTANDING"]
    :readiness ["TOO YOUNG" "DRINK OR HOLD" "DRINK" "TOO OLD"]}})

(def technical-data-keys
  [:soil :vine-age :harvest :fermentation :aging :elevage :pairing-ideas :notes
   :vintner-notes :cooperage :oak :new-oak :yeast :malo-lactic :fining
   :filtration :ph :total-acidity :residual-sugar :base-vintage :reserve-wines
   :bottling-date :release-date :production-volume :certification])

(def inventory-reasons
  {"drunk" "Drunk"
   "gift" "Gift"
   "restock" "Restock"
   "correction" "Correction"
   "return" "Return to Cellar"
   "broken" "Broken"
   "coravin_pour" "Coravin pour"
   "taken_out" "Out of cellar"
   "put_back" "Back to cellar"})

(defn out-count [wine] (or (:out_quantity wine) 0))

(defn bottle-open?
  "True while a Coravin-poured bottle is open."
  [wine]
  (some? (:open_bottle_opened_at wine)))

(defn cellar-count
  "Sealed bottles still in the cellar: stock less the open bottle and those
   taken out of it."
  [wine]
  (max
   0
   (- (or (:quantity wine) 0) (if (bottle-open? wine) 1 0) (out-count wine))))

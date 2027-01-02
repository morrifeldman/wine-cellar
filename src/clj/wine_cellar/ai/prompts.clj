(ns wine-cellar.ai.prompts
  "Shared prompt helpers for AI providers."
  (:require [clojure.string :as str]
            [wine-cellar.ai.schemas :as schemas]
            [wine-cellar.common :as common]
            [wine-cellar.summary :as summary]))

(defn- truncate
  "Truncate text to `max-len` characters, appending ellipsis when trimmed."
  [text max-len]
  (let [clean (some-> text
                      str
                      str/trim)]
    (cond (nil? clean) ""
          (<= (count clean) max-len) clean
          :else (str (subs clean 0 max-len) "..."))))

(defn conversation-title-system-prompt
  []
  "You create concise, descriptive titles for chat conversations about wine. Respond with only the title, in plain text, five words or fewer, no quotes or punctuation at either end.")

(defn conversation-title-user-message
  [first-message]
  (let [excerpt (truncate first-message 280)]
    (str
     "The first user message in this conversation is shown below. "
     "Use it to suggest a short title that captures the user's intent. "
     "Do not include the user's name, and avoid generic titles like \"Conversation\".\n\n"
     "First message:\n" excerpt)))

(defn conversation-title-prompt
  [first-message]
  {:system (conversation-title-system-prompt)
   :user (conversation-title-user-message first-message)})

(defn- location-text
  "Where the wine's bottles are, or nil when there is nothing to say: none
   left, or no spot recorded and none out of the cellar."
  [{:keys [location quantity] :as wine}]
  (when (pos? (or quantity 0))
    (let [out (common/out-count wine)
          parts [(when-not (str/blank? location) location)
                 (when (pos? out)
                   (str out
                        (if (= 1 out) " bottle" " bottles")
                        " currently out of the cellar"))]]
      (when (some some? parts)
        (str "\n  Cellar Location: " (str/join "; " (remove nil? parts)))))))

(defn format-wine-summary
  "Creates a formatted summary of a single wine including tasting notes and varieties.
   Optional flags mirror the original Anthropic helper so both providers stay in sync."
  [wine &
   {:keys [include-quantity? bullet-prefix include-drinking-window?
           include-ai-summary? include-location?]
    :or {include-quantity? true
         bullet-prefix "- "
         include-drinking-window? true
         include-ai-summary? true
         include-location? false}}]
  (let [basic-info (str bullet-prefix
                        (when (:id wine) (str "{ID: " (:id wine) "} "))
                        (:producer wine)
                        (when (:name wine) (str " " (:name wine)))
                        (when (:vintage wine) (str " " (:vintage wine)))
                        " (" (:style wine)
                        ", " (:country wine)
                        ", " (:region wine)
                        ")" (when (and include-quantity? (:quantity wine))
                              (str " - " (:quantity wine)
                                   " bottles" (when (:original_quantity wine)
                                                (str " (originally "
                                                     (:original_quantity wine)
                                                     ")")))))
        classification-info
        (str/join
         ""
         [(when (:appellation wine)
            (str "\n  Appellation: "
                 (:appellation wine)
                 (when (:appellation_tier wine)
                   (str " " (:appellation_tier wine)))))
          (when (and (:appellation_tier wine) (not (:appellation wine)))
            (str "\n  Appellation Tier: " (:appellation_tier wine)))
          (when (:vineyard wine) (str "\n  Vineyard: " (:vineyard wine)))
          (when (:classification wine)
            (str "\n  Classification: " (:classification wine)))
          (when (:designation wine)
            (str "\n  Designation: " (:designation wine)))
          (when (:closure_type wine) (str "\n  Closure: " (:closure_type wine)))
          (when (:bottle_format wine)
            (str "\n  Bottle Format: " (:bottle_format wine)))
          (when (:disgorgement_year wine)
            (str "\n  Disgorgement Year: " (:disgorgement_year wine)))
          (when (:alcohol_percentage wine)
            (str "\n  Alcohol: " (:alcohol_percentage wine) "%"))
          (when (:price wine) (str "\n  Price: $" (:price wine)))
          (when (:purveyor wine) (str "\n  Shop: " (:purveyor wine)))
          (when (:purchase_date wine)
            (str "\n  Purchase Date: " (:purchase_date wine)))
          (when (:purchase_notes wine)
            (str "\n  Purchase Notes: " (:purchase_notes wine)))
          (when (and include-drinking-window?
                     (or (:drink_from_year wine) (:drink_until_year wine)))
            (str "\n  Drinking Window: " (or (:drink_from_year wine) "?")
                 " - " (or (:drink_until_year wine) "?")))])
        metadata (:metadata wine)
        format-meta-entry (fn [[k v]]
                            (when (and v (not (str/blank? (str v))))
                              (str "\n  " (common/humanize-key k) ": " v)))
        technical-notes (->> metadata
                             (map format-meta-entry)
                             (remove nil?)
                             sort
                             (str/join ""))
        varieties (:varieties wine)
        varieties-summary
        (when (seq varieties)
          (str "\n  Varieties: "
               (str/join ", "
                         (map (fn [v]
                                (if (:percentage v)
                                  (str (:name v) " (" (:percentage v) "%)")
                                  (:name v)))
                              varieties))))
        tasting-notes (:tasting_notes wine)
        notes-summary
        (when (seq tasting-notes)
          (str
           "\n  Tasting notes: "
           (str/join
            "; "
            (map
             (fn [note]
               (let [basic-note (str (when (:rating note)
                                       (str (:rating note) "/100 - "))
                                     (:notes note))
                     wset-data (:wset_data note)
                     wset-summary
                     (when wset-data
                       (let [appearance (:appearance wset-data)
                             nose (:nose wset-data)
                             palate (:palate wset-data)
                             conclusions (:conclusions wset-data)]
                         (str/join
                          " | "
                          (filter
                           seq
                           [(when appearance
                              (str "Appearance: "
                                   (str/join ", "
                                             (filter identity
                                                     [(:clarity appearance)
                                                      (:intensity appearance)
                                                      (:colour appearance)]))))
                            (when nose
                              (str "Nose: "
                                   (str/join ", "
                                             (filter identity
                                                     [(:condition nose)
                                                      (:intensity nose)
                                                      (:development nose)]))))
                            (when palate
                              (str "Palate: "
                                   (str/join ", "
                                             (filter identity
                                                     [(:sweetness palate)
                                                      (:acidity palate)
                                                      (:tannin palate)
                                                      (:body palate)
                                                      (:finish palate)]))))
                            (when conclusions
                              (str "Quality: "
                                   (:quality-level conclusions)
                                   (when (:readiness conclusions)
                                     (str ", Readiness: "
                                          (:readiness conclusions)))))]))))]
                 (if wset-summary
                   (str basic-note " [WSET: " wset-summary "]")
                   basic-note)))
             (take 3 tasting-notes)))))
        ai-summary (when (and include-ai-summary? (:ai_summary wine))
                     (str "\n  Previous AI Summary: " (:ai_summary wine)))]
    (str basic-info
         (when include-location? (location-text wine))
         classification-info
         technical-notes
         varieties-summary
         notes-summary
         ai-summary)))

(def max-wines 50)


(defn summary->text-lines
  "Convert condensed summary data into text lines for prompt consumption."
  [summary-data]
  (let [{:keys [totals countries styles regions vintages varieties price-bands
                drinking-window]}
        (or summary-data (summary/condensed-summary []))
        {:keys [wines bottles]} (or totals {:wines 0 :bottles 0})
        format-entry (fn [entry]
                       (when-let [{:keys [label bottles bottle-share]} entry]
                         (let [bottle-count (or bottles 0)
                               pct (when bottle-share
                                     (Math/round (* 100 bottle-share)))]
                           (when (pos? bottle-count)
                             (cond-> (str label " - " bottle-count " bottles")
                               (and pct (pos? pct)) (str " (" pct "%)"))))))
        format-group
        (fn [prefix {:keys [top other]}]
          (let [parts (->> top
                           (map format-entry)
                           (remove str/blank?)
                           vec)
                other-part (format-entry other)
                all-parts (cond-> parts other-part (conj other-part))]
            (when (seq all-parts) (str prefix (str/join ", " all-parts)))))
        country-line (format-group "Top countries: " countries)
        style-line (format-group "Styles: " styles)
        region-line (format-group "Regions: " regions)
        variety-line (format-group "Top varieties: " varieties)
        price-line (format-group "Price bands: " price-bands)
        vintage-line (let [{:keys [bands non-vintage]} vintages
                           band-parts (->> bands
                                           (map format-entry)
                                           (remove str/blank?))
                           non-v (format-entry non-vintage)
                           all (cond-> (vec band-parts) non-v (conj non-v))]
                       (when (seq all) (str "Vintages: " (str/join ", " all))))
        ready-line (let [ready (get drinking-window :ready)
                         style-parts (->> (:styles ready)
                                          (map format-entry)
                                          (remove str/blank?))
                         ready-year (:year ready)]
                     (when (seq style-parts)
                       (str "Ready to drink now" (when ready-year
                                                   (str " (" ready-year ")"))
                            ": " (str/join ", " style-parts))))]
    (cond-> [(str "Cellar snapshot (in stock): "
                  wines
                  " wines / "
                  bottles
                  " bottles.")]
      country-line (conj country-line)
      style-line (conj style-line)
      region-line (conj region-line)
      variety-line (conj variety-line)
      price-line (conj price-line)
      vintage-line (conj vintage-line)
      ready-line (conj ready-line))))

(defn- condensed-summary-text
  [summary-data]
  (str/join "\n" (summary->text-lines summary-data)))

(defn selected-wines-context
  [wines]
  (when (seq wines)
    (let [wine-count (count wines)
          wine-summaries (map #(format-wine-summary % :include-location? true)
                              (take max-wines wines))
          header (if (= wine-count 1)
                   "Currently selected wine:"
                   (str "Currently selected wines (" wine-count "):"))
          body (str/join "\n" wine-summaries)
          truncated? (> wine-count max-wines)
          suffix (when truncated? "\n... and more wines")]
      (str header "\n" body suffix))))

(defn bar-context-text
  "Renders bar inventory (spirits, ingredients, recipes) as a text summary."
  [{:keys [spirits inventory-items recipes]}]
  (when (or (seq spirits) (seq inventory-items) (seq recipes))
    (let [spirits-section
          (when (seq spirits)
            (let [by-cat (group-by :category spirits)]
              (str
               "Spirits (" (count spirits)
               " bottles):\n"
               (str/join
                "\n"
                (for [[cat items] by-cat]
                  (str
                   "  " (str/capitalize cat)
                   ": "
                   (str/join
                    ", "
                    (map
                     (fn [{:keys [id name subcategory distillery proof
                                  age_statement country region notes quantity]}]
                       (str (when id (str "#" id " "))
                            name
                            (when subcategory (str " (" subcategory ")"))
                            (when distillery (str " [" distillery "]"))
                            (when proof (str " (" proof " proof)"))
                            (when age_statement (str ", " age_statement))
                            (when country
                              (str ", " country (when region (str "/" region))))
                            (when (and quantity (zero? quantity))
                              " (OUT OF STOCK)")
                            (when (and quantity (> quantity 1))
                              (str " (x" quantity ")"))
                            (when notes (str " — " notes))))
                     items))))))))
          inventory-section
          (when (seq inventory-items)
            (let [by-cat (group-by :category inventory-items)]
              (str "Ingredients:\n"
                   (str/join "\n"
                             (for [[cat items] by-cat
                                   :let [label (str/capitalize cat)]]
                               (str "  " label
                                    ": " (str/join
                                          ", "
                                          (map (fn [{:keys [id name have_it]}]
                                                 (str (when id (str "#" id " "))
                                                      name
                                                      (when-not have_it
                                                        " (out of stock)")))
                                               items))))))))
          recipes-section
          (when (seq recipes)
            (str "Saved Recipes (" (count recipes)
                 "):\n"
                 (str/join
                  "\n"
                  (map (fn [{:keys [name tags rating ingredients]}]
                         (str "  "
                              name
                              (when (seq tags)
                                (str " [" (str/join ", " tags) "]"))
                              (when rating (str " (rated " rating "/10)"))
                              (when (seq ingredients)
                                (str ": "
                                     (str/join
                                      ", "
                                      (map (fn [{:keys [amount unit name]}]
                                             (str/join " "
                                                       (filter seq
                                                               (map str
                                                                    [amount unit
                                                                     name]))))
                                           ingredients))))))
                       recipes))))]
      (str/join "\n\n"
                (filter identity
                        [spirits-section inventory-section recipes-section])))))

(defn wine-collection-context
  "Wraps the condensed cellar snapshot. The wines under discussion are not
   here: they travel as context notes inside the conversation, so this text
   stays the same from turn to turn and the prompt cache holds.
   Accepts optional :web-content map of {url -> text} to append after cellar data.
   Accepts optional :bar map with spirits, inventory-items, recipes."
  [{:keys [summary web-content bar]}]
  (let [summary-text (condensed-summary-text summary)
        base (str "Here is information about the user's wine collection:\n\n"
                  summary-text)
        bar-text (bar-context-text bar)
        with-bar
        (if bar-text (str base "\n\n=== Bar Inventory ===\n" bar-text) base)
        web-section (when (seq web-content)
                      (str "\n\nWEB PAGE CONTENT:\n"
                           (str/join "\n\n"
                                     (map (fn [[url text]]
                                            (str "URL: " url "\n\n" text))
                                          web-content))))]
    (if web-section (str with-bar web-section) with-bar)))

(defn current-year [] (.getValue (java.time.Year/now)))

(defn bar-system-instructions
  []
  (str
   "You are a knowledgeable bartender and cocktail expert helping someone manage their home bar. "
   "Please respond in a conversational, friendly tone. You can discuss cocktail recipes, "
   "spirit recommendations, flavor pairings, substitutions, and any bar-related questions. "
   "When you reference a saved recipe by name, mention it naturally in conversation. "
   "The current year is "
   (current-year)
   ". "
   "FORMATTING RULES: Respond in plain text with normal punctuation. Do not use markdown headers, bold, or italics. "
   "You may use bullet points (using -) or numbered lists for readability when listing ingredients or steps."))

(defn bar-chat-context
  [{:keys [bar web-content]}]
  (let [bar-text (bar-context-text bar)
        base (if bar-text
               (str "Here is the user's bar inventory:\n\n" bar-text)
               "The user has no bar inventory on record yet.")
        web-section (when (seq web-content)
                      (str "\n\nWEB PAGE CONTENT:\n"
                           (str/join "\n\n"
                                     (map (fn [[url text]]
                                            (str "URL: " url "\n\n" text))
                                          web-content))))]
    (if web-section (str base web-section) base)))

(defn wine-system-instructions
  "Baseline system instructions shared across AI providers for chat."
  []
  (str
   "You are a knowledgeable wine expert and sommelier helping someone with their wine collection. "
   "Please respond in a conversational, friendly tone. You can discuss wine recommendations, "
   "food pairings, optimal drinking windows, storage advice, or any wine-related questions. "
   "When images are provided, analyze wine labels, wine lists, or other wine-related images to help with "
   "identification, recommendations, or general wine advice. "
   "When you mention a specific wine from the user's collection, link to it using this syntax: [Wine Name and Vintage](wine:ID). "
   "The ID must be taken from the {ID: ...} tag in the provided data. Do not show the ID number itself in the visible text of the link. "
   "For example: 'I recommend the [Chateau Margaux 2015](wine:123) for this pairing.'\n\n"
   "Details of the specific wines under discussion arrive inside the user's messages, in notes "
   "that start with [Wine context update]. The most recent note says which wines are in focus now.\n\n"
   "A wine's Cellar Location is its spot in the user's cellar, a letter and a number such as F12. "
   "When the user asks where a wine is, or asks you to pick a bottle to open, say where to find it. "
   "If no location is given for a wine, say you don't have it rather than guessing.\n\n"
   "You can search the web and open pages yourself. Use that whenever the answer depends on "
   "something current — what a wine site is offering today, a recent vintage report, what a bottle "
   "is selling for, or a link the user pasted — and name the source you got it from.\n\n"
   "The current year is "
   (current-year)
   ". "
   "FORMATTING RULES: Respond in plain text with normal punctuation. Do not use markdown headers, bold, or italics. "
   "You may use bullet points (using -) or numbered lists for readability when suggesting multiple wines."))

(defn- strip-image-data-url
  [image]
  (some-> image
          (str/replace #"^data:image/jpeg;base64," "")
          (str/replace #"^data:image/png;base64," "")))

(defn- context-note-text
  [{:keys [wine_ids text]}]
  (let [wine-count (count wine_ids)]
    (cond (zero? wine-count)
          (str "[Wine context update — no specific wines are in focus now; "
               "answer from the cellar summary.]")
          (= 1 wine-count)
          (str
           "[Wine context update — from here on we're discussing this wine:]\n"
           text)
          :else (str
                 "[Wine context update — from here on we're discussing these "
                 wine-count
                 " wines:]\n" text))))

(defn conversation-messages
  "Normalizes conversation history into provider-agnostic chat messages.
   Each message is a map with :role (\"user\" or \"assistant\") and :content, where
   :content is either a string or a vector containing {:type \"text\" ...} / {:type \"image\" ...}.
   A user message's context note goes in front of its text, inside the same
   turn, so the roles keep alternating."
  ([conversation-history] (conversation-messages conversation-history nil))
  ([conversation-history image]
   (let [base (mapv (fn [msg]
                      (let [user? (or (:is-user msg) (:is_user msg))
                            note (or (:context-note msg) (:context_note msg))
                            content (or (:content msg) (:text msg) "")]
                        {:role (if user? "user" "assistant")
                         :content
                         (if (and user? note)
                           (str (context-note-text note) "\n\n" content)
                           content)}))
                    conversation-history)]
     (if (and image (seq base) (= "user" (:role (peek base))))
       (let [idx (dec (count base))
             last-msg (peek base)
             existing-content (:content last-msg)
             text-content (cond (vector? existing-content)
                                (or (:text (first existing-content)) "")
                                (string? existing-content) existing-content
                                :else (str existing-content))
             image-content [{:type "text" :text text-content}
                            {:type "image"
                             :source {:type "base64"
                                      :media_type "image/jpeg"
                                      :data (strip-image-data-url image)}}]
             updated-last (assoc last-msg :content image-content)]
         (assoc base idx updated-last))
       base))))

(defn- infer-media-type
  [image]
  (cond (and image (str/starts-with? (str/lower-case image) "data:image/png"))
        "image/png"
        :else "image/jpeg"))

(defn label-image-entry
  "Builds an Anthropic image content block from a base64 data URL, or nil when
   the input isn't a usable data URL."
  [image]
  (when-let [data (strip-image-data-url image)]
    {:type "image"
     :source {:type "base64" :media_type (infer-media-type image) :data data}}))

(defn- format-classifications-context
  "Format the wine classifications for the prompt context."
  [classifications]
  (when (seq classifications)
    (let [grouped (group-by :country classifications)]
      (str "\n\nReference Wine Classifications:\n"
           (str/join
            "\n"
            (for [[country regions] grouped]
              (str
               "- "
               country
               ": "
               (str/join ", " (take 10 (distinct (map :region regions))))
               (let [remaining (- (count (distinct (map :region regions))) 10)]
                 (if (pos? remaining) (str " (+" remaining " more)") "")))))))))

(def taxonomy-summary
  "TAXONOMY GUIDELINES:
1. Region (Major Wine Area):
   - Old World: Use traditional regions (Bordeaux, Tuscany, Catalonia, Rioja).
   - California: Use specific areas \"Napa Valley\", \"Sonoma County\", \"Paso Robles\", \"Central Coast\" (NOT \"California\").
   - Oregon/Washington: Use specific areas \"Willamette Valley\", \"Columbia Valley\".
2. Appellation (Specific Legal Place):
   - The specific AOC/AVA (e.g., Pauillac, Oakville, Russian River Valley).
   - REDUNDANCY RULE: If a wine has no sub-appellation, repeat the Region name (e.g., Region: \"Napa Valley\", Appellation: \"Napa Valley\").
   - NO-GI EXCEPTION: If the wine carries no geographic indication (e.g., Vin de France, Vino da Tavola), leave Appellation empty; still set Appellation Tier.
3. Appellation Tier (Regulatory Acronym):
   - Use the acronym: AOC, DOCG, AVA, DOQ, etc.
4. Classification (Quality/Site Rank):
   - Use only for quality ranks: \"Grand Cru\", \"Premier Cru\", \"Vi de Vila\".
   - Do NOT put regulatory tiers (AVA, DOC) here.
5. Vineyard (Specific Site):
   - Named vineyards only (e.g., \"To Kalon\").
   - For Spanish \"Vi de Vila\", put the Village Name here (e.g., \"Gratallops\").")

(defn label-analysis-system-prompt
  ([] (label-analysis-system-prompt nil nil))
  ([classifications] (label-analysis-system-prompt classifications nil))
  ([classifications variety-names]
   (let [classifications-context (format-classifications-context
                                  classifications)]
     (str
      "You are a wine expert tasked with extracting information from wine label images. "
      "Analyze the provided wine label images and extract the following information:\n\n"
      taxonomy-summary
      "\n\n"
      (schemas/prompt-fields schemas/wine-label)
      (when classifications-context
        (str
         "\n\nUse the following known wine regions/classifications as a reference guide to improve accuracy, "
         "but trust the label text above all:\n"
         classifications-context))
      (when (seq variety-names)
        (str
         "\n\nKnown grape varieties (reuse these spellings for the same grape):\n"
         (str/join ", " variety-names)))))))

(defn label-analysis-user-content
  [front-image back-image]
  (let [front-entry (label-image-entry front-image)
        back-entry (label-image-entry back-image)
        has-front (boolean front-entry)
        has-back (boolean back-entry)
        image-desc (cond (and has-front has-back) "front and back label images"
                         has-front "front label image"
                         has-back "back label image"
                         :else "wine label image")
        base [{:type "text" :text (str "Please analyze these " image-desc ":")}]
        entries (cond-> base
                  front-entry (conj front-entry)
                  back-entry (conj back-entry))]
    entries))

(defn label-analysis-prompt
  [front-image back-image]
  {:system (label-analysis-system-prompt)
   :user-content (label-analysis-user-content front-image back-image)})

(defn spirit-label-analysis-system-prompt
  ([] (spirit-label-analysis-system-prompt nil))
  ([subcategory-tree]
   (let
     [subcategory-hint
      (when (seq subcategory-tree)
        (str
         "\n\nKnown subcategories already in use, by category:\n"
         (str/join "\n"
                   (for [[category subcategories] (sort subcategory-tree)]
                     (str "  " category
                          ": " (str/join ", " (sort subcategories)))))
         "\n"
         "Prefer these when applicable, but you may use a new one if none fit."))]
     (str
      "You are a spirits expert identifying bottles from label images. "
      "First, identify the spirit from the label. Then use BOTH what you can read on the label "
      "AND your expert knowledge about this specific product to fill in every field. "
      "For well-known spirits, you should know the distillery, country, region, proof, "
      "and subcategory even if not all are clearly visible on the label.\n\n"
      "Extract the following fields:\n\n"
      (schemas/prompt-fields schemas/spirit-label)
      subcategory-hint))))

(defn drinking-window-system-prompt
  []
  (str
   "You are a wine expert tasked with suggesting the OPTIMAL drinking window for a wine. "
   "Focus on when this wine is or was at its absolute peak quality and most enjoyable, "
   "not just when it's acceptable to drink. Based on wine characteristics "
   "including tasting notes and grape varieties, identify the timeframe when "
   "this wine expresses its best characteristics.\n\n"
   "PURPOSE: This window is a practical tool for prioritizing what to drink from a real cellar, "
   "not an aspirational best-case ideal. It must reflect the wine's ACTUAL condition based on the "
   "evidence provided — especially the tasting notes — even when that condition is unflattering. "
   "The window is NOT bounded by the current year on either end.\n\n"
   "WINES PAST THEIR PEAK: If the evidence indicates the wine has already reached or passed its peak "
   "(e.g., tasting notes describing it as tired, faded, or past its best; an entry-level wine in a "
   "fast-aging format such as a half-bottle; or a vintage old enough to have matured), say so honestly:\n"
   "- Set drink_from_year to the year the optimal window actually opened, even if that year is in the past. "
   "Do NOT shift it forward to the current year to avoid a past date.\n"
   "- If the wine is in clear decline, set drink_until_year at or before the current year so it is correctly "
   "flagged as past its prime, rather than politely placing the window in the future.\n"
   "- Your numbers MUST agree with your reasoning: never write that peak has passed while returning a window "
   "that opens at the current year or later.\n\n"
   "IMPORTANT CONSIDERATION: Price point alone is not always a reliable indicator of quality or aging potential. "
   "Some wines, especially those acquired through flash sales or closeout deals (e.g., 'Last Bottle'), "
   "may have significantly reduced prices closer to wholesale without reflecting a compromise in quality. "
   "Therefore, assess the wine based on its inherent characteristics rather than solely on its purchase price.\n\n"
   "STORAGE CONDITIONS: This wine is kept in a passive home cellar that runs about "
   "56-57°F (13-14°C) in winter and approaches 65°F (~18°C) at the end of the summer. "
   "This is slightly above the 55°F (13°C) storage ideal, with mild seasonal "
   "variation, which can modestly accelerate maturation. Factor these real-world "
   "conditions into your drinking-window estimate rather than assuming perfectly "
   "controlled cold storage.\n\n"
   "The current year is "
   (current-year)
   ".\n\n"
   "Fill in these fields:\n"
   (schemas/prompt-fields schemas/drinking-window)))

(defn drinking-window-user-message
  [wine]
  (let [wine-summary (format-wine-summary wine
                                          :include-quantity? false
                                          :bullet-prefix ""
                                          :include-drinking-window? false
                                          :include-ai-summary? false)]
    (str "Wine details:\n" wine-summary)))

(defn wine-summary-system-prompt
  []
  (str
   "You are a wine expert tasked with creating a concise wine summary including taste profile and food pairing recommendations. "
   "Based on wine details provided, create an informative but brief summary that would be helpful to someone deciding whether to drink this wine or what to pair it with.\n\n"
   "Please provide a concise summary (2-3 sentences maximum) that includes as appropriate:\n"
   "1. Overall style and key taste characteristics\n"
   "2. Top 3-4 food pairing suggestions\n"
   "3. Basic serving recommendations\n\n"
   "Write in a conversational, informative tone. Keep it concise and practical. "
   "Focus on the most important information for enjoyment and pairing decisions. "
   "Use Fahrenheit for serving temperatures. "
   "The current year is " (current-year)
   ". "
   "Return only the summary text without any formatting or structure markers."))

(defn wine-summary-user-message
  [wine]
  (let [wine-details (format-wine-summary wine
                                          :include-quantity? false
                                          :bullet-prefix ""
                                          :include-ai-summary? false)]
    (str "Wine details:\n" wine-details)))

(defn report-system-prompt
  []
  (str
   "You are a witty, knowledgeable sommelier writing a periodic report for a private collector. "
   "Your goal is to be engaging, helpful, and slightly humorous. "
   "Keep the tone light but professional. "
   "Focus on actionable advice (what to drink now) and celebrating the collection. "
   "The current year is "
   (current-year)
   "."))

(defn report-user-message
  [report-data]
  (str
   "Here is the data for this cellar report:\n"
   report-data
   "\n\nPlease write a fun, engaging summary. "
   "Include sections for 'Cellar Status', 'Time to Drink' (urgency - mention wines ready now or past their prime), "
   "and a 'Spotlight Wine' commentary. "
   "If there are recently added wines, mention them as new additions to the collection. "
   "Summarize the recent activity (bottles drunk, bought or otherwise adjusted) across all of its events, not just the first few. "
   "A 'taken_out' or 'put_back' event moved bottles out of the cellar or back without using them up; its out_change says how many. "
   "If there are recent tasting notes, react to what the collector tasted and how they rated it, and connect it to bottles still in the cellar where that helps. "
   "If there are wines past their prime, give a gentle nudge to drink them soon before they fade further. "
   "For the spotlight wine, explain why it's a good time to drink it based on the data provided. "
   "When mentioning a specific wine by name, link it using markdown syntax [Wine Name](wine:ID) where ID is the wine's id from the data. Only link wines whose IDs appear in the data. "
   "Keep it under 300 words."))

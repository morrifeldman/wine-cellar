(ns wine-cellar.reports.core
  (:require [jsonista.core :as json]
            [next.jdbc :as jdbc]
            [wine-cellar.ai.core :as ai]
            [wine-cellar.db.connection :refer [ds q-many q-one]])
  (:import [java.time LocalDate]))

(defn- get-date-range
  []
  (let [today (LocalDate/now)
        ;; For "periodic" reports, we can still use the week start to
        ;; debounce generation, or just use today's date if we want
        ;; on-demand. Let's stick to "week-start" logic for the database
        ;; key to avoid spamming reports daily, but call it "report-date".
        report-date (.minusDays today (.getValue (.getDayOfWeek today)))
        last-week (.minusWeeks today 1)]
    {:today today
     :report-date report-date
     :last-week last-week
     :current-year (.getYear today)}))

(defn- fetch-drink-now-wines
  [tx current-year]
  (q-many tx
          {:select [:id :producer :name :vintage :region :quantity]
           :from :wines
           :where [:and [:> :quantity 0] [:<= :drink_from_year current-year]
                   [:>= :drink_until_year current-year]]
           :order-by [[:drink_until_year :asc] [:quantity :desc]]
           :limit 50}))

(defn- fetch-expiring-wines
  [tx current-year]
  (q-many
   tx
   {:select [:id :producer :name :vintage :region :quantity :drink_until_year]
    :from :wines
    :where [:and [:> :quantity 0] [:<= :drink_until_year (+ current-year 1)]
            [:>= :drink_until_year current-year]]
    :order-by [[:drink_until_year :asc]]}))

(defn- fetch-recent-activity
  [tx last-week-date]
  (q-many tx
          {:select [:ih.wine_id :ih.change_amount :ih.reason :ih.new_quantity
                    :ih.out_change :ih.notes :ih.occurred_at :w.producer :w.name
                    :w.vintage]
           :from [[:inventory_history :ih]]
           :join [[:wines :w] [:= :ih.wine_id :w.id]]
           :where [:>= :ih.created_at last-week-date]
           :order-by [[:ih.created_at :desc]]}))

(defn- fetch-recent-tasting-notes
  "The user's own notes written in the period; imported critic notes are left
   out."
  [tx last-week-date]
  (q-many tx
          {:select [:tn.wine_id :tn.tasting_date :tn.rating :tn.notes
                    :w.producer :w.name :w.vintage]
           :from [[:tasting_notes :tn]]
           :join [[:wines :w] [:= :tn.wine_id :w.id]]
           :where [:and [:>= :tn.created_at last-week-date]
                   [:not [:= :tn.is_external true]]]
           :order-by [[:tn.created_at :desc]]}))

(defn- fetch-past-prime-wines
  [tx current-year]
  (q-many tx
          {:select [:id :producer :name :vintage :region :quantity
                    :drink_until_year]
           :from :wines
           :where [:and [:> :quantity 0] [:< :drink_until_year current-year]]
           :order-by [[:drink_until_year :asc]]}))

(defn- fetch-recently-added-wines
  [tx last-week-date]
  (q-many tx
          {:select [:id :producer :name :vintage :region :quantity :created_at]
           :from :wines
           :where [:>= :created_at last-week-date]
           :order-by [[:created_at :desc]]}))

(defn- select-highlight-wine
  [drink-now-wines]
  (when (seq drink-now-wines) (rand-nth (take 20 drink-now-wines))))

(defn- generate-report-data
  [tx]
  (let [{:keys [today current-year last-week]} (get-date-range)
        drink-now (fetch-drink-now-wines tx current-year)
        expiring (fetch-expiring-wines tx current-year)
        past-prime (fetch-past-prime-wines tx current-year)
        recent-added (fetch-recently-added-wines tx last-week)
        recent-activity (fetch-recent-activity tx last-week)
        recent-tastings (fetch-recent-tasting-notes tx last-week)
        highlight (select-highlight-wine drink-now)]
    {:generated-at (str today)
     :period-start (str last-week)
     :period-end (str today)
     :drink-now-count (count drink-now)
     :expiring-count (count expiring)
     :past-prime-count (count past-prime)
     :recently-added-count (count recent-added)
     :recent-activity-count (count recent-activity)
     :highlight-wine highlight
     :drink-now-sample (take 5 drink-now)
     :expiring-sample (take 5 expiring)
     :past-prime-sample (take 5 past-prime)
     :recently-added-sample (take 5 recent-added)
     ;; Every event in the period, so the commentary can cover all of it
     :recent-activity recent-activity
     :recent-tasting-notes recent-tastings
     ;; Full ID lists for interaction
     :drink-now-ids (mapv :id drink-now)
     :expiring-ids (mapv :id expiring)
     :past-prime-ids (mapv :id past-prime)
     :recently-added-ids (mapv :id recent-added)
     :recent-activity-ids (mapv :wine_id recent-activity)}))

(defn- save-report!
  [tx report-date data-json ai-text highlight-id]
  (q-one tx
         {:insert-into :cellar_reports
          :values [{:report_date report-date
                    :summary_data [:cast data-json :jsonb]
                    :ai_commentary ai-text
                    :highlight_wine_id highlight-id}]
          :on-conflict [:report_date]
          :do-update-set {:summary_data [:cast data-json :jsonb]
                          :ai_commentary ai-text
                          :highlight_wine_id highlight-id
                          :updated_at [:now]}
          :returning :*}))

(defn list-reports
  []
  (q-many ds
          {:select [:id :report_date]
           :from :cellar_reports
           :order-by [[:report_date :desc]]}))

(defn get-report-by-id
  [id]
  (q-one ds {:select [:*] :from :cellar_reports :where [:= :id id]}))

(defn generate-report!
  "Generates and saves a cellar report. Returns the report record."
  ([] (generate-report! {}))
  ([{:keys [force?]}]
   (jdbc/with-transaction
    [tx ds]
    (let [{:keys [report-date]} (get-date-range)
          _ (tap> ["Fetching cellar report for date:" report-date])
          existing (q-one tx
                          {:select [:*]
                           :from :cellar_reports
                           :where [:= :report_date report-date]})
          ;; Check if the existing report has the new ID fields (stale
          ;; check)
          summary-data (:summary_data existing)
          has-ids? (boolean (and summary-data
                                 (:drink-now-ids summary-data)
                                 (:past-prime-ids summary-data)
                                 (:recently-added-ids summary-data)))
          stale? (and existing (not has-ids?))
          should-generate? (or (nil? existing) stale? force?)
          ;; The configured default, like the rest of the app before the
          ;; user picks a provider in the UI.
          selected-provider ai/default-provider]
      (if (not should-generate?)
        (do (tap> "Returning existing report from database") existing)
        (let
          [_ (tap> [(cond
                      force? "Forcing regeneration..."
                      stale?
                      "Existing report is stale (missing IDs). Regenerating..."
                      :else "No existing report found. Generating...")
                    "with provider:" selected-provider])
           data (generate-report-data tx)
           _ (tap> ["Generated data keys:" (keys data)])
           model-name (get-in (ai/get-model-info) [:models selected-provider])
           data (assoc data
                       :ai-provider (name selected-provider)
                       :ai-model model-name)
           data-json (json/write-value-as-string data)
           ai-response
           (try
             (ai/generate-report-commentary selected-provider data-json)
             (catch Exception e
               (tap> ["AI Report Generation Failed:" (.getMessage e)])
               "The sommelier is currently unavailable to provide commentary, but your cellar statistics have been updated."))
           highlight-id (get-in data [:highlight-wine :id])]
          (save-report! tx report-date data-json ai-response highlight-id)))))))

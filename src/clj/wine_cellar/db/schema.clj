(ns wine-cellar.db.schema
  (:require [wine-cellar.common :as common]))

;; Type definitions
(def create-wine-style-type
  {:raw
   ["DO $$ BEGIN "
    "IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'wine_style') THEN "
    "CREATE TYPE wine_style AS ENUM " [:inline (vec common/wine-styles)]
    "; END IF; END $$;"]})

;; CREATE TYPE only runs on a fresh DB; this adds any style common has
;; gained since, so a new style works on an existing one too.
(def add-wine-style-values
  (for [style common/wine-styles]
    {:raw ["ALTER TYPE wine_style ADD VALUE IF NOT EXISTS " [:inline style]]}))

;; Table schemas
(def classifications-table-schema
  {:create-table [:wine_classifications :if-not-exists]
   :with-columns
   [[:id :integer :generated :by-default :as :identity :primary-key]
    [:country :varchar [:not nil]] [:region :varchar [:not nil]]
    [:appellation :varchar] [:appellation_tier :varchar]
    [:classification :varchar] [:created_at :timestamp [:default [:now]]]
    [[:constraint :wine_classifications_natural_key] :unique-nulls-not-distinct
     [:composite :country :region :appellation :appellation_tier
      :classification]]]})

#_(sql/format classifications-table-schema)

(def wines-table-schema
  {:create-table [:wines :if-not-exists]
   :with-columns
   [[:id :integer :generated :by-default :as :identity :primary-key]
    [:producer :varchar] [:country :varchar [:not nil]]
    [:region :varchar [:not nil]] [:appellation :varchar]
    [:appellation_tier :varchar] [:classification :varchar] [:vineyard :varchar]
    [:designation :varchar] [:name :varchar] [:vintage :integer :null]
    [:style :wine_style] [:location :varchar] [:closure_type :varchar]
    [:bottle_format :varchar [:default "Standard (750ml)"]] [:purveyor :varchar]
    [:quantity :integer [:not nil] [:default 0]] [:original_quantity :integer]
    [:price :decimal [10 2]] [:purchase_date :date] [:purchase_notes :text]
    [:drink_from_year :integer] [:drink_until_year :integer]
    [:alcohol_percentage :decimal [4 2]] [:disgorgement_year :integer]
    [:dosage :decimal [6 2]] [:tasting_window_commentary :text]
    [:verified :boolean [:default false]] [:ai_summary :text]
    [:label_image :bytea] [:label_thumbnail :bytea] [:back_label_image :bytea]
    [:metadata :jsonb] [:open_bottle_opened_at :timestamptz]
    [:open_bottle_oz_poured :numeric [5 2]]
    ;; Bottles pulled from the cellar but not drunk yet, still counted in
    ;; :quantity.
    [:out_quantity :integer [:not nil] [:default 0]]
    [[:constraint :valid_tasting_window]
     [:check
      [:or [:= :drink_from_year] [:= :drink_until_year]
       [:<= :drink_from_year :drink_until_year]]]]
    [:created_at :timestamp [:default [:now]]]
    [:updated_at :timestamp [:default [:now]]]]})

#_(sql/format wines-table-schema)

(def tasting-notes-table-schema
  {:create-table [:tasting_notes :if-not-exists]
   :with-columns
   [[:id :integer :generated :by-default :as :identity :primary-key]
    [:wine_id :integer] [:tasting_date :date] [:notes :text]
    [:rating :integer [:check (into [:between :rating] common/rating-range)]]
    [:is_external :boolean [:default false]] [:source :varchar]
    [:is_blind :boolean [:default false]] [:wset_data :jsonb]
    [:created_at :timestamp [:default [:now]]]
    [:updated_at :timestamp [:default [:now]]]
    [[:foreign-key :wine_id] :references [:entity :wines] [:nest :id] :on-delete
     :cascade]]})
#_(sql/format tasting-notes-table-schema)

(def ai-conversations-table-schema
  {:create-table [:ai_conversations :if-not-exists]
   :with-columns
   [[:id :integer :generated :by-default :as :identity :primary-key]
    [:user_email :varchar [:not nil]] [:title :varchar]
    [:wine_ids :integer :array] [:wine_search_state :jsonb]
    [:auto_tags :varchar :array] [:provider :varchar [:default "anthropic"]]
    [:chat_type :varchar [:default "wine"]] [:pinned :boolean [:default false]]
    [:total_tokens_used :integer [:default 0]]
    [:created_at :timestamp [:default [:now]]]
    [:updated_at :timestamp [:default [:now]]]
    [:last_message_at :timestamp [:default [:now]]]]})
#_(sql/format ai-conversations-table-schema)

(def ai-conversation-messages-table-schema
  {:create-table [:ai_conversation_messages :if-not-exists]
   :with-columns
   [[:id :integer :generated :by-default :as :identity :primary-key]
    [:conversation_id :integer [:not nil]] [:is_user :boolean [:not nil]]
    [:content :text [:not nil]] [:image_data :bytea] [:tokens_used :integer]
    [:context_note :jsonb] [:created_at :timestamp [:default [:now]]]
    [[:foreign-key :conversation_id] :references [:ai_conversations :id]
     :on-delete :cascade]]})

(def ensure-messages-fts-column
  {:raw
   ["DO $$ BEGIN "
    "IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME='ai_conversation_messages' AND COLUMN_NAME='fts_content') THEN "
    "ALTER TABLE ai_conversation_messages ADD COLUMN fts_content tsvector GENERATED ALWAYS AS (to_tsvector('english', content)) STORED; "
    "CREATE INDEX IF NOT EXISTS idx_messages_fts_content ON ai_conversation_messages USING GIN (fts_content); "
    "END IF; END $$;"]})
#_(sql/format ai-conversation-messages-table-schema)


;; View schemas
(def enriched-wines-view-schema
  {:create-or-replace-view [:enriched-wines]
   :select
   [:w.*
    [{:select :tn.rating
      :from [[:tasting_notes :tn]]
      :where [:and [:= :tn.wine_id :w.id] [:not [:= :tn.is_external true]]
              [:not [:= :tn.rating nil]]]
      :order-by [[:tn.tasting_date :desc]]
      :limit [:inline 1]} :latest_internal_rating]
    ;; The last thing done with the bottles: a stock change (out, back,
    ;; drunk, poured, ...), one's own tasting note, or adding the wine.
    ;; GREATEST skips the NULLs of a wine with neither.
    [[:greatest :w.created_at
      {:select [[[:max :ih.occurred_at]]]
       :from [[:inventory_history :ih]]
       :where [:= :ih.wine_id :w.id]}
      {:select [[[:max :tn.tasting_date]]]
       :from [[:tasting_notes :tn]]
       :where [:and [:= :tn.wine_id :w.id] [:not [:= :tn.is_external true]]]}]
     :last_activity_at]
    [{:select [[[:round [:avg :tn.rating]]]]
      :from [[:tasting_notes :tn]]
      :where [:and [:= :tn.wine_id :w.id] [:= :tn.is_external true]
              [:not [:= :tn.rating nil]]]} :average_external_rating]
    [{:select [[[:coalesce
                 [:json_agg
                  [:inline
                   [:json_build_object [:inline "id"] :gv.id [:inline "name"]
                    :gv.name [:inline "percentage"] :wgv.percentage]
                   [:raw "ORDER BY"] :gv.name]] [:inline "[]"]]]]
      :from [[:wine_grape_varieties :wgv]]
      :join [[:grape_varieties :gv] [:= :wgv.variety_id :gv.id]]
      :where [:= :wgv.wine_id :w.id]} :varieties]
    [{:select [[[:coalesce
                 [:json_agg
                  [:inline
                   [:json_build_object [:inline "id"] :tn.id [:inline "notes"]
                    :tn.notes [:inline "rating"] :tn.rating
                    [:inline "tasting_date"] :tn.tasting_date
                    [:inline "is_external"] :tn.is_external [:inline "source"]
                    :tn.source [:inline "wset_data"] :tn.wset_data
                    [:inline "is_blind"] :tn.is_blind] [:raw "ORDER BY"]
                   :tn.tasting_date [:raw "DESC"]]] [:inline "[]"]]]]
      :from [[:tasting_notes :tn]]
      :where [:= :tn.wine_id :w.id]} :tasting_notes]]
   :from [[:wines :w]]})
#_(sql/format enriched-wines-view-schema)

;; Grape varieties tables
(def grape-varieties-table-schema
  {:create-table [:grape_varieties :if-not-exists]
   :with-columns [[:id :integer :generated :by-default :as :identity
                   :primary-key] [:name :varchar [:not nil] :unique]
                  [:created_at :timestamp [:default [:now]]]]})
#_(sql/format grape-varieties-table-schema)

(def wine-grape-varieties-table-schema
  {:create-table [:wine_grape_varieties :if-not-exists]
   :with-columns [[:wine_id :integer [:not nil]]
                  [:variety_id :integer [:not nil]] [:percentage :decimal [5 2]]
                  [[:constraint :wine_grape_varieties_pkey]
                   [:primary-key :wine_id :variety_id]]
                  [[:foreign-key :wine_id] :references [:wines :id] :on-delete
                   :cascade]
                  [[:foreign-key :variety_id] :references [:grape_varieties :id]
                   :on-delete :cascade]
                  [[:constraint :percentage_range]
                   [:check
                    [:or [:= :percentage nil]
                     [:and [:>= :percentage 0] [:<= :percentage 100]]]]]
                  [:created_at :timestamp [:default [:now]]]]})
#_(sql/format wine-grape-varieties-table-schema)

(def inventory-history-table-schema
  {:create-table [:inventory_history :if-not-exists]
   :with-columns
   [[:id :integer :generated :by-default :as :identity :primary-key]
    [:wine_id :integer [:not nil]] [:change_amount :integer [:not nil]]
    [:reason :varchar [:not nil]] [:previous_quantity :integer]
    [:new_quantity :integer] [:original_quantity :integer]
    [:occurred_at :timestamp [:default [:now]]]
    [:created_at :timestamp [:default [:now]]] [:notes :text]
    [:oz :numeric [5 2]]
    ;; What the row did to the wine's out_quantity; NULL if not recorded.
    [:out_change :integer]
    [:finished_open_bottle :boolean [:not nil] [:default false]]
    [[:foreign-key :wine_id] :references [:wines :id] :on-delete :cascade]]})

(def cellar-reports-table-schema
  {:create-table [:cellar_reports :if-not-exists]
   :with-columns [[:id :integer :generated :by-default :as :identity
                   :primary-key] [:report_date :date :unique [:not nil]]
                  [:summary_data :jsonb [:not nil]] [:ai_commentary :text]
                  [:highlight_wine_id :integer]
                  [:viewed :boolean [:default false]]
                  [:created_at :timestamp [:default [:now]]]
                  [:updated_at :timestamp [:default [:now]]]
                  [[:foreign-key :highlight_wine_id] :references [:wines :id]
                   :on-delete :set-null]]})

(def sensor-readings-table-schema
  {:create-table [:sensor_readings :if-not-exists]
   :with-columns
   [[:id :bigserial :primary-key] [:device_id :varchar [:not nil]]
    [:recorded_by :varchar] [:temperatures :jsonb]
    [:humidity_pct :double-precision] [:pressure_hpa :double-precision]
    [:illuminance_lux :double-precision] [:co2_ppm :double-precision]
    [:battery_mv :integer] [:leak_detected :boolean [:default false]]
    [:notes :text] [:measured_at :timestamptz [:default [:now]]]
    [:created_at :timestamp [:default [:now]]]]})

(def sensor-temperatures-table-schema
  {:create-table [:sensor_temperatures :if-not-exists]
   :with-columns [[:id :bigserial :primary-key] [:reading_id :bigint [:not nil]]
                  [:sensor_addr :varchar [:not nil]]
                  [:temperature_c :double-precision [:not nil]]
                  [[:foreign-key :reading_id] :references [:sensor_readings :id]
                   :on-delete :cascade]
                  [[:constraint :sensor_temperatures_reading_sensor_unique]
                   :unique [:composite :reading_id :sensor_addr]]]})

(def devices-table-schema
  {:create-table [:devices :if-not-exists]
   :with-columns
   [[:id :bigserial :primary-key] [:device_id :varchar [:not nil]]
    {:raw ["CONSTRAINT devices_device_id_unique UNIQUE (device_id)"]}
    [:status :varchar [:not nil] [:default "pending"]]
    [:claim_code_hash :varchar] [:refresh_token_hash :varchar]
    [:token_expires_at :timestamptz] [:last_seen :timestamptz]
    [:firmware_version :varchar] [:capabilities :jsonb] [:sensor_config :jsonb]
    [:notes :text] [:created_at :timestamp [:default [:now]]]
    [:updated_at :timestamp [:default [:now]]]]})

(def spirits-table-schema
  {:create-table [:spirits :if-not-exists]
   :with-columns [[:id :integer :generated :by-default :as :identity
                   :primary-key] [:name :varchar [:not nil]]
                  [:category :varchar [:not nil]] [:subcategory :varchar]
                  [:distillery :varchar] [:country :varchar] [:region :varchar]
                  [:age_statement :varchar] [:proof :integer]
                  [:quantity :integer [:default 1]] [:price :numeric [10 2]]
                  [:purchase_date :date] [:location :varchar] [:notes :text]
                  [:created_at :timestamptz [:default [:now]]]
                  [:updated_at :timestamptz [:default [:now]]]]})

(def bar-inventory-items-table-schema
  {:create-table [:bar_inventory_items :if-not-exists]
   :with-columns
   [[:id :integer :generated :by-default :as :identity :primary-key]
    [:name :varchar [:not nil]] [:category :varchar [:not nil]]
    [:have_it :boolean [:default false]] [:sort_order :integer [:default 0]]
    [:created_at :timestamptz [:default [:now]]]]})

(def cocktail-recipes-table-schema
  {:create-table [:cocktail_recipes :if-not-exists]
   :with-columns
   [[:id :integer :generated :by-default :as :identity :primary-key]
    [:name :varchar [:not nil]] [:caption :varchar] [:description :text]
    [:ingredients :jsonb [:not nil] [:default [:raw "'[]'::jsonb"]]]
    [:instructions :text] [:timers :jsonb] [:notes :text]
    [:tags :varchar :array] [:source :varchar] [:rating :integer]
    [:created_at :timestamptz [:default [:now]]]
    [:updated_at :timestamptz [:default [:now]]]]})

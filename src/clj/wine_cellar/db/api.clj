(ns wine-cellar.db.api
  (:require [clojure.string :as str]
            [honey.sql :as sql]
            [next.jdbc :as jdbc]
            [jsonista.core :as json]
            [wine-cellar.common :as common]
            [wine-cellar.db.connection :refer [db-opts ds q-many q-one]])
  (:import [java.security MessageDigest]
           [java.sql Date Timestamp]
           [java.time Instant]
           [java.util Base64 HexFormat]))

;; Single-row CRUD on tables keyed by :id. Callers convert rows to and from
;; their table's column types.
(defn- get-by-id [table id] (q-one {:select :* :from table :where [:= :id id]}))

(defn- insert!
  ([table row] (insert! ds table row))
  ([tx-or-ds table row]
   (q-one tx-or-ds {:insert-into table :values [row] :returning :*})))

(defn- update-by-id!
  "Updates the row and returns it, or nil when there is no such row."
  [table id row]
  (q-one {:update table :set row :where [:= :id id] :returning :*}))

(defn- delete-by-id!
  "Deletes the row; true when there was one."
  ([table id] (delete-by-id! table :id id))
  ([table id-column id]
   (-> (q-one {:delete-from table :where [:= id-column id]})
       :next.jdbc/update-count
       (or 0)
       pos?)))

;; Helper functions for SQL generation
(defn ->pg-array
  "Convert a Clojure collection into a PostgreSQL array literal string.
  Returns nil when collection itself is nil. Empty collections become '{}'."
  [coll]
  (when coll
    (let [format-item (fn [item]
                        (cond (string? item) (str "\""
                                                  (-> item
                                                      (str/replace "\\" "\\\\")
                                                      (str/replace "\"" "\\\""))
                                                  "\"")
                              (keyword? item) (recur (name item))
                              :else (str item)))
          items (map format-item (remove nil? coll))]
      {:raw (str "'{" (str/join "," items) "}'")})))

(defn sql-cast [sql-type field] [:cast field sql-type])

(defn- ->jsonb
  "Encodes a value for a jsonb column; nil stays nil (NULL)."
  [v]
  (some->> v
           json/write-value-as-string
           (sql-cast :jsonb)))

(defn- ->sql-date
  [^String date-string]
  (some-> date-string
          (subs 0 10)
          (Date/valueOf)))

(defn- ->sql-timestamp
  [^String input]
  (when input
    (try (Timestamp/from (Instant/parse input))
         (catch Exception _
           (try (let [date (java.time.LocalDate/parse input)]
                  (Timestamp/from (-> date
                                      (.atStartOfDay (java.time.ZoneId/of
                                                      "UTC"))
                                      .toInstant)))
                (catch Exception _ nil))))))

(defn- timestamp->iso-string
  [value]
  (when value
    (-> ^Timestamp value
        .toInstant
        str)))

(defn base64->bytes
  [^String base64-string]
  (when base64-string
    (let [base64-content
          (str/replace base64-string #"^data:image/[^;]+;base64," "")
          decoder (Base64/getDecoder)]
      (.decode decoder (.getBytes base64-content "UTF-8")))))

(defn bytes->base64
  [bytes]
  (when bytes
    (str "data:image/jpeg;base64,"
         (String. (.encode (Base64/getEncoder) bytes) "UTF-8"))))

(defn wine->db-wine
  [{:keys [style label_image label_thumbnail back_label_image purchase_date
           metadata]
    :as wine}]
  (cond-> wine
    purchase_date (update :purchase_date ->sql-date)
    style (update :style (partial sql-cast :wine_style))
    metadata (update :metadata ->jsonb)
    label_image (update :label_image base64->bytes)
    label_thumbnail (update :label_thumbnail base64->bytes)
    back_label_image (update :back_label_image base64->bytes)))

(defn tasting-note->db-tasting-note
  [{:keys [tasting_date wset_data] :as note}]
  (cond-> note
    tasting_date (update :tasting_date ->sql-date)
    wset_data (update :wset_data ->jsonb)))

(defn conversation->db-conversation
  [{:keys [wine_ids auto_tags wine_search_state] :as conversation}]
  (cond-> conversation
    wine_ids (update :wine_ids #(->pg-array %))
    auto_tags (update :auto_tags #(->pg-array %))
    (contains? conversation :provider)
    (update :provider
            (fn [value]
              (cond (keyword? value) (name value)
                    (string? value) (str/lower-case value)
                    (nil? value) nil
                    :else (str value))))
    wine_search_state (update :wine_search_state ->jsonb)))

(defn conversation-message->db-message
  [{:keys [image_data context_note] :as message}]
  (cond-> message
    image_data (update :image_data base64->bytes)
    context_note (update :context_note ->jsonb)))

(defn db-conversation-message->message
  [{:keys [image_data] :as message}]
  (cond-> message image_data (update :image_data bytes->base64)))

(defn db-conversation->conversation
  [conversation]
  (cond-> conversation
    (contains? conversation :provider) (update :provider
                                               (fn [value]
                                                 (when value
                                                   (-> value
                                                       str/lower-case
                                                       keyword))))))

(defn- md5-hex
  "Hex MD5 of `bytes`, the same string PostgreSQL's md5() gives."
  [^bytes bytes]
  (.formatHex (HexFormat/of) (.digest (MessageDigest/getInstance "MD5") bytes)))

(defn db-wine->wine
  [{:keys [label_image label_thumbnail back_label_image] :as db-wine}]
  (cond-> db-wine
    ;; The list fetches thumbnails by URL, keyed on this, so a wine row
    ;; that carries its thumbnail also says which one it is (nil once
    ;; removed, so the card drops it).
    (contains? db-wine :label_thumbnail) (assoc :label_thumbnail_version
                                                (some-> label_thumbnail
                                                        md5-hex))
    label_image (update :label_image bytes->base64)
    label_thumbnail (update :label_thumbnail bytes->base64)
    back_label_image (update :back_label_image bytes->base64)))

(defn sensor-reading->db-row
  [{:keys [measured_at temperatures] :as condition}]
  (cond-> condition
    measured_at (update :measured_at ->sql-timestamp)
    temperatures (update :temperatures ->jsonb)))

(defn db-sensor-reading->reading
  [{:keys [measured_at created_at] :as row}]
  (-> row
      (cond-> measured_at (update :measured_at timestamp->iso-string))
      (cond-> created_at (update :created_at timestamp->iso-string))))

(defn- instant->sql-timestamp
  [^Instant instant]
  (some-> instant
          Timestamp/from))

(defn device->db-device
  [{:keys [capabilities sensor_config token_expires_at last_seen] :as device}]
  (cond-> device
    capabilities (update :capabilities ->jsonb)
    sensor_config (update :sensor_config ->jsonb)
    (instance? Instant token_expires_at) (update :token_expires_at
                                                 instant->sql-timestamp)
    (instance? Instant last_seen) (update :last_seen instant->sql-timestamp)))

(defn db-device->device
  [{:keys [token_expires_at last_seen created_at updated_at] :as row}]
  (-> row
      (cond-> token_expires_at (update :token_expires_at timestamp->iso-string))
      (cond-> last_seen (update :last_seen timestamp->iso-string))
      (cond-> created_at (update :created_at timestamp->iso-string))
      (cond-> updated_at (update :updated_at timestamp->iso-string))))

(defn get-db-schema
  []
  (->> (q-many {:select [:t.table_name :t.table_type :c.column_name
                         :c.data_type]
                :from [[:information_schema.tables :t]]
                :join [[:information_schema.columns :c]
                       [:and [:= :t.table_name :c.table_name]
                        [:= :t.table_schema :c.table_schema]]]
                :where [:and [:= :t.table_schema "public"]
                        [:in :t.table_type ["BASE TABLE" "VIEW"]]]
                :order-by [:t.table_name :c.ordinal_position]})
       (group-by (juxt :table_name :table_type))
       (map (fn [[[table-name table-type] columns]]
              {:table_name table-name
               :table_type table-type
               :columns (mapv #(select-keys % [:column_name :data_type])
                              columns)}))
       (sort-by :table_name)
       vec))

(defn execute-sql-query
  "Executes a raw SQL query string and returns the result."
  [sql-string]
  (jdbc/execute! ds [sql-string] db-opts))

(defn ping-db
  "Simple function to test database connectivity"
  []
  (jdbc/execute-one! ds ["SELECT 1 as result"] db-opts))

;; Wine operations
(defn create-wine
  ([wine] (create-wine ds wine))
  ([tx-or-ds wine]
   (-> (q-one
        tx-or-ds
        {:insert-into :wines :values [(wine->db-wine wine)] :returning :*})
       db-wine->wine)))

(defn create-conversation!
  "Create a new AI conversation row."
  ([conversation] (create-conversation! ds conversation))
  ([tx-or-ds {:keys [user_email] :as conversation}]
   (assert user_email "user_email is required to create a conversation")
   (let [db-row (-> conversation
                    (dissoc :user_email)
                    (conversation->db-conversation)
                    (assoc :user_email user_email))]
     (some-> (q-one
              tx-or-ds
              {:insert-into :ai_conversations :values [db-row] :returning :*})
             db-conversation->conversation))))

(defn list-conversations-for-user
  "Return conversations for the given user ordered by recent activity.
   Optionally filter by search text matching title or message content.
   chat-type defaults to 'wine' when not provided."
  ([user-email] (list-conversations-for-user user-email nil nil))
  ([user-email search-text]
   (list-conversations-for-user user-email search-text nil))
  ([user-email search-text chat-type]
   (let [resolved-type (or chat-type "wine")
         search-text (some-> search-text
                             str/trim)
         base-query {:select [:c.*]
                     :from [[:ai_conversations :c]]
                     :where [:and [:= :c.user_email user-email]
                             [:= :c.chat_type resolved-type]]
                     :order-by [[:c.pinned :desc] [:c.last_message_at :desc]
                                [:c.created_at :desc]]}
         query
         (if (str/blank? search-text)
           base-query
           (let [ts-query [:websearch_to_tsquery [:cast "english" :regconfig]
                           search-text]
                 pattern (str "%" search-text "%")
                 ;; A literal-text regex, passed as a bound parameter.
                 regex (str/replace search-text #"[\\.+*?()\[\]{}^$|]" "\\\\$0")
                 occurrence-count
                 [:raw
                  ["(SELECT COUNT(*) FROM ai_conversation_messages m2, "
                   "LATERAL regexp_matches(m2.content, " [:lift regex]
                   ", 'gi') matches WHERE m2.conversation_id = c.id)"]]]
             {:select [[[:coalesce occurrence-count 0] :match_count] :c.*]
              :from [[:ai_conversations :c]]
              :left-join [[:ai_conversation_messages :m]
                          [:and [:= :c.id :m.conversation_id]
                           [:raw ["m.fts_content @@ " ts-query]]]]
              :where [:and [:= :c.user_email user-email]
                      [:= :c.chat_type resolved-type]]
              :group-by [:c.id]
              :having [:or [:ilike :c.title pattern] [:> [:count :m.id] 0]]
              :order-by [[:match_count :desc] [:c.last_message_at :desc]]}))
         sql-vec (sql/format query)]
     (->> (jdbc/execute! ds sql-vec db-opts)
          (map db-conversation->conversation)
          vec))))

(defn get-conversation
  [conversation-id]
  (some-> (q-one
           {:select :* :from :ai_conversations :where [:= :id conversation-id]})
          db-conversation->conversation))

(defn- latest-context-note
  [tx conversation-id]
  (:context_note (q-one tx
                        {:select :context_note
                         :from :ai_conversation_messages
                         :where [:and [:= :conversation_id conversation-id]
                                 [:not= :context_note nil]]
                         :order-by [[:created_at :desc] [:id :desc]]
                         :limit 1})))

(defn- current-wine-ids
  "The conversation's wine_ids follow its latest context note. Conversations
   from before notes existed keep whatever wine_ids they already had."
  [tx conversation-id]
  (when-let [note (latest-context-note tx conversation-id)]
    {:wine_ids (->pg-array (or (:wine_ids note) []))}))

(defn append-conversation-message!
  "Insert a message and update parent metadata atomically."
  [{:keys [conversation_id tokens_used context_note] :as message}]
  (jdbc/with-transaction
   [tx ds]
   (let [inserted (q-one tx
                         {:insert-into :ai_conversation_messages
                          :values [(conversation-message->db-message message)]
                          :returning :*})
         token-inc (or tokens_used 0)]
     (q-one tx
            {:update :ai_conversations
             :set (cond-> {:last_message_at [:now]
                           :updated_at [:now]
                           :total_tokens_used [:+ :total_tokens_used token-inc]}
                    context_note (assoc :wine_ids
                                        (->pg-array (:wine_ids context_note))))
             :where [:= :id conversation_id]
             :returning :*})
     (db-conversation-message->message inserted))))

(defn- refresh-conversation-metadata!
  "Recalculate and persist the aggregate metadata for a conversation.
   Returns the updated conversation map."
  [tx conversation-id]
  (let [{:keys [total_tokens last_created_at]}
        (q-one tx
               {:select [[[:coalesce [:sum :tokens_used] 0] :total_tokens]
                         [[:max :created_at] :last_created_at]]
                :from :ai_conversation_messages
                :where [:= :conversation_id conversation-id]})
        metadata (merge {:total_tokens_used total_tokens
                         :updated_at [:now]
                         :last_message_at (or last_created_at [:now])}
                        (current-wine-ids tx conversation-id))]
    (some-> (q-one tx
                   {:update :ai_conversations
                    :set metadata
                    :where [:= :id conversation-id]
                    :returning :*})
            db-conversation->conversation)))

(defn update-conversation-message!
  "Update an existing conversation message and optionally truncate later messages.
   Returns the updated message, any deleted message ids, and the refreshed conversation."
  [{:keys [conversation_id message_id content image_data tokens_used
           context_note truncate_after?]
    :as opts}]
  (jdbc/with-transaction
   [tx ds]
   (let [set-map (cond-> {:content content}
                   (contains? opts :image_data)
                   (assoc :image_data (base64->bytes image_data))
                   (contains? opts :tokens_used) (assoc :tokens_used
                                                        tokens_used)
                   (contains? opts :context_note)
                   (assoc :context_note (->jsonb context_note)))
         updated (some-> (q-one tx
                                {:update :ai_conversation_messages
                                 :set set-map
                                 :where [:and [:= :id message_id]
                                         [:= :conversation_id conversation_id]]
                                 :returning :*})
                         db-conversation-message->message)]
     (when-not updated
       (throw (ex-info "Conversation message not found"
                       {:status 404
                        :conversation-id conversation_id
                        :message-id message_id})))
     (let [deleted (when truncate_after?
                     (q-many tx
                             {:delete-from :ai_conversation_messages
                              :where [:and [:= :conversation_id conversation_id]
                                      [:> :id message_id]]
                              :returning [:id :tokens_used]}))
           conversation (refresh-conversation-metadata! tx conversation_id)]
       {:message updated
        :deleted-message-ids (vec (map :id deleted))
        :conversation conversation}))))

(defn fork-conversation!
  "Copy a conversation and its first `message-count` messages into a new
   conversation. Returns the new conversation and its messages."
  [conversation-id message-count]
  (jdbc/with-transaction
   [tx ds]
   (let [copied-columns [:user_email :wine_ids :wine_search_state :auto_tags
                         :provider :chat_type]
         fork (-> (q-one tx
                         {:insert-into
                          [[:ai_conversations (conj copied-columns :title)]
                           {:select (conj copied-columns
                                          [[:|| :title [:inline " (fork)"]]])
                            :from :ai_conversations
                            :where [:= :id conversation-id]}]
                          :returning :*})
                  db-conversation->conversation)
         message-columns [:is_user :content :image_data :tokens_used
                          :context_note :created_at]
         kept-ids {:select :id
                   :from :ai_conversation_messages
                   :where [:= :conversation_id conversation-id]
                   :order-by [[:created_at :asc] [:id :asc]]
                   :limit message-count}]
     (q-many tx
             {:insert-into [[:ai_conversation_messages
                             (conj message-columns :conversation_id)]
                            {:select (conj message-columns
                                           [[:inline (:id fork)]])
                             :from :ai_conversation_messages
                             :where [:in :id kept-ids]
                             :order-by [[:created_at :asc] [:id :asc]]}]})
     {:conversation (if-let [wine-ids (current-wine-ids tx (:id fork))]
                      (db-conversation->conversation
                       (q-one tx
                              {:update :ai_conversations
                               :set wine-ids
                               :where [:= :id (:id fork)]
                               :returning :*}))
                      fork)
      :messages (q-many tx
                        {:select :*
                         :from :ai_conversation_messages
                         :where [:= :conversation_id (:id fork)]
                         :order-by [[:created_at :asc] [:id :asc]]})})))

(defn list-messages-for-conversation
  [conversation-id]
  (q-many {:select :*
           :from :ai_conversation_messages
           :where [:= :conversation_id conversation-id]
           :order-by [[:created_at :asc] [:id :asc]]}))

(defn delete-conversation!
  ([conversation-id] (delete-conversation! ds conversation-id))
  ([tx-or-ds conversation-id]
   (q-one tx-or-ds
          {:delete-from :ai_conversations
           :where [:= :id conversation-id]
           :returning :id})))

(defn update-conversation!
  ([conversation-id updates] (update-conversation! ds conversation-id updates))
  ([tx-or-ds conversation-id updates]
   (let [sanitized
         (-> updates
             (dissoc :id :user_email :created_at :updated_at :last_message_at)
             (conversation->db-conversation))
         set-map (assoc sanitized :updated_at [:now])]
     (if (seq sanitized)
       (some-> (q-one tx-or-ds
                      {:update :ai_conversations
                       :set set-map
                       :where [:= :id conversation-id]
                       :returning :*})
               db-conversation->conversation)
       (get-conversation conversation-id)))))

(defn wine-exists? [id] (q-one {:select :id :from :wines :where [:= :id id]}))

(def wine-list-fields
  [:id :producer :country :region :appellation :appellation_tier :classification
   :vineyard :designation :name :vintage :style :closure_type :bottle_format
   :location :purveyor :quantity :original_quantity :price :drink_from_year
   :drink_until_year :alcohol_percentage :disgorgement_year :dosage
   ;; Not the thumbnail itself: inlining every label made the list
   ;; megabytes. Cards fetch it by URL, versioned on this hash.
   [[:md5 :label_thumbnail] :label_thumbnail_version] :created_at :updated_at
   :last_activity_at :verified :purchase_date :purchase_notes
   :latest_internal_rating :average_external_rating :varieties :metadata
   :open_bottle_opened_at :open_bottle_oz_poured :out_quantity])

(defn get-wines-for-list
  []
  ;; Listing columns explicitly to leave the images out. The :varieties
  ;; JSON is auto-parsed by our PgObject ext.
  (mapv db-wine->wine
        (q-many {:select wine-list-fields
                 :from :enriched_wines
                 :order-by [[:created_at :desc]]})))

(defn get-all-metadata-keys
  []
  (->> (q-many {:select-distinct [[[:jsonb_object_keys :metadata]]]
                :from :wines
                :where [:not [:= :metadata nil]]})
       (map :jsonb_object_keys)
       vec))

(defn get-wine
  [id include-images?]
  (-> (q-one {:select (if include-images? :* wine-list-fields)
              :from :enriched_wines
              :where [:= :id id]})
      db-wine->wine))

(defn get-wine-thumbnail
  "The label thumbnail's JPEG bytes, or nil."
  [id]
  (:label_thumbnail
   (q-one {:select [:label_thumbnail] :from :wines :where [:= :id id]})))

(def enriched-wine-fields-for-ai
  (conj wine-list-fields :tasting_notes :tasting_window_commentary :ai_summary))

(defn get-enriched-wines-by-ids
  "Get enriched wines with full tasting notes for AI chat context (no images)"
  [wine-ids]
  (when (seq wine-ids)
    (mapv db-wine->wine
          (q-many {:select enriched-wine-fields-for-ai
                   :from :enriched_wines
                   :where [:in :id wine-ids]
                   :order-by [[:created_at :desc]]}))))

(defn update-wine!
  [id wine]
  (-> (q-one {:update :wines
              :set (assoc (wine->db-wine wine) :updated_at [:now])
              :where [:= :id id]
              :returning :*})
      db-wine->wine))

(def ^:private stock-columns
  [:id :quantity :original_quantity :open_bottle_opened_at
   :open_bottle_oz_poured :out_quantity])

(defn- stock
  [tx id]
  (q-one tx
         {:select (conj stock-columns :bottle_format)
          :from :wines
          :where [:= :id id]}))

(defn- record-history!
  "Logs a stock change for the wine. `entry` gives :change_amount, :reason and
   optionally :notes, :oz, :occurred_at, :out_change and
   :finished_open_bottle."
  [tx wine new-quantity entry]
  (q-one tx
         {:insert-into :inventory_history
          :values [(merge {:wine_id (:id wine)
                           :previous_quantity (:quantity wine)
                           :new_quantity new-quantity
                           :original_quantity (:original_quantity wine)}
                          entry)]}))

(defn- clamp-out!
  "Keeps the out-of-cellar count within the sealed bottles left (stock less any open
   bottle), so a bottle broken, corrected away or opened when the cellar has
   none left comes from those taken out. Returns the wine's stock columns."
  [tx id]
  (q-one tx
         {:update :wines
          :set {:out_quantity [:least :out_quantity
                               [:greatest 0
                                [:- :quantity
                                 [:case [:= :open_bottle_opened_at nil] 0 :else
                                  1]]]]}
          :where [:= :id id]
          :returning stock-columns}))

(defn- set-stock!
  "Updates the wine's stock columns and returns them."
  [tx id changes]
  (q-one
   tx
   {:update :wines :set (assoc changes :updated_at [:now]) :where [:= :id id]})
  (clamp-out! tx id))

(def ^:private nothing-open
  {:open_bottle_opened_at nil :open_bottle_oz_poured nil})

(defn- uses-open-bottle?
  "Whether going down to `new-quantity` takes the wine's open bottle too.
   Sealed ones go first."
  [wine new-quantity]
  (boolean (and (:open_bottle_opened_at wine) (< new-quantity 1))))

(defn- finish-bottle!
  "Uses up the open bottle: one fewer in stock, nothing open."
  [tx wine {:keys [notes occurred_at]}]
  (let [new-qty (max 0 (dec (:quantity wine)))]
    (record-history! tx
                     wine
                     new-qty
                     (cond-> {:change_amount -1
                              :reason "drunk"
                              :notes notes
                              :finished_open_bottle true}
                       occurred_at (assoc :occurred_at
                                          (->sql-timestamp occurred_at))))
    (set-stock! tx (:id wine) (assoc nothing-open :quantity new-qty))))

(def ^:private out-first-reasons
  "Reasons whose bottles come from those already out of the cellar first."
  #{"drunk" "gift"})

(defn- out-taken
  "The change to a wine's out count when `n` of its bottles go for `reason`,
   with `out` of them out of the cellar: zero or negative."
  [reason out n]
  (if (out-first-reasons reason) (- (min out n)) 0))

(defn- laid-down-change
  "How much a history row raises its wine's laid-down count: only restocks do."
  [{:keys [reason change_amount]}]
  (if (= reason "restock") change_amount 0))

(defn- change-laid-down
  "Adds `delta` to the wine's laid-down count, never going below
   `new-quantity`. A blank count isn't known, so it stays blank."
  [{:keys [original_quantity]} delta new-quantity]
  (some-> original_quantity
          (+ delta)
          (max new-quantity)))

(defn adjust-quantity
  "Adds `adjustment` bottles (negative to remove) and logs why. A restock also
   raises original_quantity, unless that is blank. Using up the last bottle
   closes it if it was open. Returns the wine's stock columns."
  ([id adjustment] (adjust-quantity id adjustment {}))
  ([id adjustment {:keys [reason notes occurred_at]}]
   (jdbc/with-transaction
    [tx ds]
    (let [wine (stock tx id)
          new-quantity (+ (:quantity wine 0) adjustment)
          reason (or reason (if (neg? adjustment) "drunk" "return"))
          restock? (= reason "restock")
          finishes-open? (uses-open-bottle? wine new-quantity)
          out (:out_quantity wine 0)
          out-change (when (and (out-first-reasons reason) (neg? adjustment))
                       (out-taken reason out (- adjustment)))
          wine (cond-> wine
                 (and restock? (:original_quantity wine))
                 (update :original_quantity + adjustment))]
      (when (neg? new-quantity)
        (throw (ex-info "Adjustment would make quantity negative"
                        {:status 400 :wine-id id})))
      (record-history! tx
                       wine
                       new-quantity
                       (cond-> {:change_amount adjustment
                                :reason reason
                                :notes notes
                                :out_change out-change
                                :finished_open_bottle finishes-open?}
                         occurred_at (assoc :occurred_at
                                            (->sql-timestamp occurred_at))))
      (set-stock! tx
                  id
                  (cond-> {:quantity new-quantity}
                    finishes-open? (merge nothing-open)
                    restock? (assoc :original_quantity
                                    (:original_quantity wine))
                    out-change (assoc :out_quantity (+ out out-change))))))))

(defn take-out-of-cellar
  "Takes `n` sealed bottles out of the cellar (negative `n` puts
   them back). They stay in stock until drunk or gifted. Returns the wine's stock
   columns."
  [id n]
  (jdbc/with-transaction
   [tx ds]
   (let [wine (stock tx id)
         sealed (- (:quantity wine 0) (if (:open_bottle_opened_at wine) 1 0))
         new-out (+ (:out_quantity wine 0) n)]
     (when (zero? n)
       (throw (ex-info "Nothing to move" {:status 400 :wine-id id})))
     (when (neg? new-out)
       (throw (ex-info "No bottles out of the cellar to put back"
                       {:status 400 :wine-id id})))
     (when (> new-out sealed)
       (throw (ex-info "No bottles left in the cellar to move"
                       {:status 400 :wine-id id})))
     (record-history! tx
                      wine
                      (:quantity wine)
                      {:change_amount 0
                       :reason (if (pos? n) "taken_out" "put_back")
                       :out_change n})
     (set-stock! tx id {:out_quantity new-out}))))

(defn coravin-pour
  "Record a Coravin pour of `oz` ounces from wine `id`. Opens a bottle on the
  first pour (one already out of the cellar, if any) and auto-finishes when
  total poured reaches the bottle volume (derived from bottle_format).
  :occurred_at dates the pour, and the opening when it is the first. Returns
  the wine's stock columns."
  ([id oz] (coravin-pour id oz {}))
  ([id oz {:keys [notes occurred_at]}]
   (jdbc/with-transaction
    [tx ds]
    (let [wine (stock tx id)
          opening? (nil? (:open_bottle_opened_at wine))
          poured (+ (double (or (:open_bottle_oz_poured wine) 0)) (double oz))]
      (when (zero? (:quantity wine 0))
        (throw (ex-info "No bottles available to pour from"
                        {:status 400 :wine-id id})))
      (record-history! tx
                       wine
                       (:quantity wine)
                       (cond-> {:change_amount 0
                                :reason "coravin_pour"
                                :oz oz
                                :notes (when (seq notes) notes)}
                         occurred_at (assoc :occurred_at
                                            (->sql-timestamp occurred_at))))
      ;; Like a drink, a bottle opened is one already taken out.
      (when (and opening? (pos? (:out_quantity wine 0)))
        (set-stock! tx id {:out_quantity (dec (:out_quantity wine))}))
      (if (>= poured (common/bottle-format->oz (:bottle_format wine)))
        (finish-bottle! tx
                        wine
                        {:notes "Auto-finished after Coravin pours"
                         :occurred_at occurred_at})
        (set-stock! tx
                    id
                    (cond-> {:open_bottle_oz_poured poured}
                      opening? (assoc :open_bottle_opened_at
                                      (or (->sql-timestamp occurred_at)
                                          [:now])))))))))

(defn finish-open-bottle
  "Mark the currently open bottle for wine `id` as finished. Decrements quantity
  by 1, clears open state, and writes a 'drunk' inventory_history row. Returns
  the wine's stock columns, or nil if no bottle is open."
  ([id] (finish-open-bottle id {}))
  ([id {:keys [notes occurred_at]}]
   (jdbc/with-transaction [tx ds]
                          (let [wine (stock tx id)]
                            (when (:open_bottle_opened_at wine)
                              (finish-bottle! tx
                                              wine
                                              {:notes
                                               (or notes "Finished open bottle")
                                               :occurred_at occurred_at}))))))

(defn get-inventory-history
  [wine-id]
  (q-many {:select :*
           :from :inventory_history
           :where [:= :wine_id wine-id]
           :order-by [[:occurred_at :desc] [:id :desc]]}))

(defn- last-finish-id
  "Id of the newest history row that used up an open bottle, or 0. Ids mark the
   order because, unlike occurred_at, they can't be edited."
  [tx wine-id]
  (or (:id (q-one tx
                  {:select [[[:max :id] :id]]
                   :from :inventory_history
                   :where [:and [:= :wine_id wine-id] :finished_open_bottle]}))
      0))

(defn- open-bottle-pours
  "The open bottle's Coravin pours, oldest first: those since the last bottle
   was finished."
  [tx wine-id]
  (q-many tx
          {:select [:oz :occurred_at]
           :from :inventory_history
           :where [:and [:= :wine_id wine-id] [:= :reason "coravin_pour"]
                   [:> :id (last-finish-id tx wine-id)]]
           :order-by [:id]}))

(defn- total-oz [pours] (reduce + 0 (keep :oz pours)))

(defn- recompute-open-poured!
  "Recompute the wine's open_bottle_oz_poured from the open bottle's pours.
  No-op when the wine has no open bottle."
  [tx wine-id]
  (when (:open_bottle_opened_at (stock tx wine-id))
    (set-stock! tx
                wine-id
                {:open_bottle_oz_poured (total-oz
                                         (open-bottle-pours tx wine-id))})))

(defn- reopen-bottle!
  "Reopens the bottle that deleted history `row` had finished, with its pours.
   Pours made since then join it. Nothing reopens if a later bottle was
   finished too: those pours came from that one, so this one is sealed."
  [tx {:keys [id wine_id occurred_at]}]
  (when (< (last-finish-id tx wine_id) id)
    (let [pours (open-bottle-pours tx wine_id)]
      (set-stock! tx
                  wine_id
                  {:open_bottle_opened_at (or (:occurred_at (first pours))
                                              occurred_at)
                   :open_bottle_oz_poured (total-oz pours)}))))

(defn- edited-out-change
  "What history `row` did to its wine's out count once its :change_amount moves
   by `delta`, with `out` bottles out now. More bottles gone come from those out
   first; fewer return to the cellar before any go back out."
  [{:keys [reason change_amount out_change]} delta out]
  (let [out-change (or out_change 0)]
    (if (neg? delta)
      (+ out-change (out-taken reason out (- delta)))
      (max out-change (min 0 (+ change_amount delta))))))

(defn update-inventory-history!
  "Update an inventory_history row. Editing :change_amount adjusts the wine's
  live quantity by the delta (e.g. correcting a drink from 1 to 2 bottles
  removes one more bottle), and its out count for a drink or gift, and keeps
  the row's own balance snapshot consistent.
  The laid-down count follows when the row is, or stops being, a restock.
  Removing the last bottle closes it if it was open. Throws if the adjustment
  would drive quantity negative, or add too few bottles to cover the open one."
  [id updates]
  (let [valid-updates
        (select-keys updates [:occurred_at :reason :notes :oz :change_amount])
        set-map (cond-> valid-updates
                  (:occurred_at valid-updates) (update :occurred_at
                                                       ->sql-timestamp))]
    (when (seq set-map)
      (jdbc/with-transaction
       [tx ds]
       (let [existing (q-one tx
                             {:select [:wine_id :reason :change_amount
                                       :new_quantity :original_quantity
                                       :out_change]
                              :from :inventory_history
                              :where [:= :id id]})
             edited (merge existing valid-updates)
             delta (if (and existing (:change_amount edited))
                     (- (:change_amount edited) (:change_amount existing))
                     0)
             laid-down-delta (if (and existing (:change_amount edited))
                               (- (laid-down-change edited)
                                  (laid-down-change existing))
                               0)
             wine (when-not (and (zero? delta) (zero? laid-down-delta))
                    (stock tx (:wine_id existing)))
             new-q (when wine (+ (:quantity wine) delta))
             finishes-open? (and wine (uses-open-bottle? wine new-q))
             out-change (when-not (zero? delta)
                          (edited-out-change
                           (assoc existing :reason (:reason edited))
                           delta
                           (:out_quantity wine)))
             set-map
             (cond-> set-map
               (not (zero? delta)) (assoc :new_quantity
                                          (+ (:new_quantity existing) delta)
                                          :out_change out-change)
               finishes-open? (assoc :finished_open_bottle true)
               (and (not (zero? laid-down-delta)) (:original_quantity existing))
               (assoc :original_quantity
                      (+ (:original_quantity existing) laid-down-delta)))]
         (when wine
           (when (neg? new-q)
             (throw (ex-info "Adjustment would make quantity negative"
                             {:status 400 :wine-id (:wine_id existing)})))
           (when (and finishes-open? (pos? (:change_amount edited)))
             (throw (ex-info "Adjustment would remove the open bottle"
                             {:status 400 :wine-id (:wine_id existing)})))
           (set-stock!
            tx
            (:wine_id existing)
            (cond-> {:quantity new-q}
              finishes-open? (merge nothing-open)
              ;; Swap the row's old effect for its new one.
              out-change (assoc :out_quantity
                                (+ (:out_quantity wine)
                                   (- out-change
                                      (or (:out_change existing) 0))))
              (not (zero? laid-down-delta))
              (assoc :original_quantity
                     (change-laid-down wine laid-down-delta new-q)))))
         (let [updated (q-one tx
                              {:update :inventory_history
                               :set set-map
                               :where [:= :id id]
                               :returning :*})]
           (when (and updated (= "coravin_pour" (:reason updated)))
             (recompute-open-poured! tx (:wine_id updated)))
           updated))))))

(defn- undo-stock-change!
  "Reverses what history `row` did to its wine's stock: bottles come back or
   go away again (a restock also lowers the laid-down count), those that were
   out of the cellar go back out, and a move out or back is undone. A finished
   bottle is open again. Throws rather than leave stock negative or take away
   the open bottle."
  [tx
   {:keys [wine_id reason change_amount out_change finished_open_bottle]
    :as row}]
  (let [wine (stock tx wine_id)
        out (:out_quantity wine 0)]
    (case reason
      ;; Older moves have no out_change: each was a single bottle. Some of
      ;; those taken out may be gone since, and set-stock! caps those put
      ;; back at the sealed bottles left.
      ("taken_out" "put_back")
      (let [moved (or out_change (if (= reason "taken_out") 1 -1))]
        (set-stock! tx wine_id {:out_quantity (max 0 (- out moved))}))
      (when-not (zero? change_amount)
        (let [new-quantity (- (:quantity wine 0) change_amount)
              open (if (:open_bottle_opened_at wine) 1 0)]
          (when (< new-quantity open)
            (throw (ex-info (str "Can't undo: only "
                                 (- (:quantity wine 0) open)
                                 (if (pos? open) " unopened" "")
                                 " in stock to take back")
                            {:status 400 :wine-id wine_id})))
          (set-stock! tx
                      wine_id
                      (cond-> {:quantity new-quantity
                               :out_quantity (- out (or out_change 0))}
                        (= reason "restock") (assoc :original_quantity
                                                    (change-laid-down
                                                     wine
                                                     (- (laid-down-change row))
                                                     new-quantity))))
          (when finished_open_bottle (reopen-bottle! tx row)))))))

(defn delete-inventory-history!
  "Deletes history row `id` and undoes its effect on the wine's stock (a
   Coravin pour instead comes off the open bottle's running total)."
  [id]
  (jdbc/with-transaction
   [tx ds]
   (let [row (q-one tx
                    {:select [:id :wine_id :reason :change_amount :occurred_at
                              :out_change :finished_open_bottle]
                     :from :inventory_history
                     :where [:= :id id]})
         deleted?
         (-> (q-one tx {:delete-from :inventory_history :where [:= :id id]})
             :next.jdbc/update-count
             pos?)]
     (when row
       (if (= "coravin_pour" (:reason row))
         (recompute-open-poured! tx (:wine_id row))
         (undo-stock-change! tx row)))
     deleted?)))

(defn delete-wine! [id] (delete-by-id! :wines id))

;; Classification operations
(defn create-or-update-classification
  "Returns an existing classification matching the given fields, or creates a new one."
  ([classification]
   (jdbc/with-transaction [tx ds]
                          (create-or-update-classification tx classification)))
  ([tx classification]
   (or (q-one tx
              {:select :*
               :from :wine_classifications
               :where [:and [:= :country (:country classification)]
                       [:= :region (:region classification)]
                       [:= [:coalesce :appellation ""]
                        [:coalesce (:appellation classification) ""]]
                       [:= [:coalesce :appellation_tier ""]
                        [:coalesce (:appellation_tier classification) ""]]
                       [:= [:coalesce :classification ""]
                        [:coalesce (:classification classification) ""]]]})
       (q-one tx
              {:insert-into :wine_classifications
               :values [classification]
               :returning :*}))))

(defn- find-or-create-grape-variety!
  "The variety's id, matching an existing name case-insensitively."
  [tx variety-name]
  (:id (or (q-one tx
                  {:select [:id]
                   :from :grape_varieties
                   :where [:= [:lower :name] (str/lower-case variety-name)]})
           (insert! tx :grape_varieties {:name variety-name}))))

(defn create-wine-with-classification!
  "Creates the wine, its classification if new, and its grape varieties
  (each found or created by name) in one transaction."
  [{:keys [varieties] :as wine}]
  (jdbc/with-transaction
   [tx ds]
   (when (and (:country wine) (:region wine))
     (create-or-update-classification tx
                                      (select-keys
                                       wine
                                       [:country :region :appellation
                                        :appellation_tier :classification])))
   (let [created (create-wine tx (dissoc wine :varieties))]
     (doseq [{:keys [variety_name percentage]} varieties
             :let [variety-name (str/trim variety_name)]
             :when (seq variety-name)]
       (q-one tx
              {:insert-into :wine_grape_varieties
               :values [{:wine_id (:id created)
                         :variety_id
                         (find-or-create-grape-variety! tx variety-name)
                         :percentage percentage}]
               :on-conflict [:wine_id :variety_id]
               :do-update-set {:percentage :excluded.percentage}}))
     created)))

(defn get-classifications
  []
  (q-many {:select :*
           :from :wine_classifications
           :order-by [:country :region :appellation]}))

(defn get-classification [id] (get-by-id :wine_classifications id))

(defn update-classification!
  [id classification]
  (update-by-id! :wine_classifications id classification))

(defn delete-classification! [id] (delete-by-id! :wine_classifications id))

(defn get-regions-by-country
  [country]
  (q-many {:select [:distinct :region]
           :from :wine_classifications
           :where [:= :country country]
           :order-by [:region]}))

(defn get-appellations-by-region
  [country region]
  (q-many {:select [:distinct :appellation]
           :from :wine_classifications
           :where [:and [:= :country country] [:= :region region]]
           :order-by [:appellation]}))

;; Tasting Notes Operations
(defn create-tasting-note
  ([note] (create-tasting-note ds note))
  ([ds-or-tx note]
   (insert! ds-or-tx
            :tasting_notes
            (assoc (tasting-note->db-tasting-note note) :updated_at [:now]))))

(defn update-tasting-note!
  [id note]
  (update-by-id!
   :tasting_notes
   id
   (assoc (tasting-note->db-tasting-note note) :updated_at [:now])))

(defn get-tasting-note [id] (get-by-id :tasting_notes id))

(defn get-tasting-notes-by-wine
  [wine-id]
  (q-many {:select :*
           :from :tasting_notes
           :where [:= :wine_id wine-id]
           :order-by [[:tasting_date :desc]]}))

(defn delete-tasting-note! [id] (delete-by-id! :tasting_notes id))

(defn get-tasting-note-sources
  "Returns a list of unique source names from external tasting notes"
  []
  (->> (q-many {:select-distinct [:source]
                :from :tasting_notes
                :where [:and [:= :is_external true] [:not [:= :source nil]]
                        [:not [:= :source ""]]]
                :order-by [[:source :asc]]})
       (map :source)))

;; Blind Tasting Operations
(defn get-blind-tastings
  "Returns all blind tasting notes (both linked and unlinked)"
  []
  (q-many {:select [:tn.* [:w.producer :wine_producer] [:w.name :wine_name]
                    [:w.vintage :wine_vintage] [:w.country :wine_country]
                    [:w.region :wine_region]]
           :from [[:tasting_notes :tn]]
           :left-join [[:wines :w] [:= :tn.wine_id :w.id]]
           :where [:or [:= :tn.wine_id nil] [:= :tn.is_blind true]]
           :order-by [[:tn.created_at :desc]]}))

(defn create-blind-tasting
  "Create a blind tasting note (no wine_id)"
  [note]
  (q-one {:insert-into :tasting_notes
          :values [(-> note
                       (dissoc :wine_id)
                       tasting-note->db-tasting-note
                       (assoc :updated_at [:now]))]
          :returning :*}))

(defn link-blind-tasting
  "Link a blind tasting note to a wine and mark it as blind"
  [note-id wine-id]
  (q-one {:update :tasting_notes
          :set {:wine_id wine-id :is_blind true :updated_at [:now]}
          :where [:and [:= :id note-id] [:= :wine_id nil]]
          :returning :*}))

;; Grape Varieties Operations
(defn create-grape-variety [name] (insert! :grape_varieties {:name name}))

(defn get-all-grape-varieties
  []
  (q-many {:select :* :from :grape_varieties :order-by [:name]}))

(defn get-grape-variety [id] (get-by-id :grape_varieties id))

(defn update-grape-variety!
  [id name]
  (update-by-id! :grape_varieties id {:name name}))

(defn delete-grape-variety! [id] (delete-by-id! :grape_varieties id))

;; Wine Grape Varieties Operations
(defn associate-grape-variety-with-wine
  [wine-id variety-id percentage]
  (q-one {:insert-into :wine_grape_varieties
          :values
          [{:wine_id wine-id :variety_id variety-id :percentage percentage}]
          :on-conflict [:wine_id :variety_id]
          :do-update-set {:percentage :excluded.percentage}
          :returning :*}))

(defn get-wine-grape-varieties
  [wine-id]
  (q-many {:select [:wgv.* [:gv.name :variety_name]]
           :from [[:wine_grape_varieties :wgv]]
           :join [[:grape_varieties :gv] [:= :wgv.variety_id :gv.id]]
           :where [:= :wgv.wine_id wine-id]
           :order-by [:gv.name]}))

(defn remove-grape-variety-from-wine
  [wine-id variety-id]
  (q-one {:delete-from :wine_grape_varieties
          :where [:and [:= :wine_id wine-id] [:= :variety_id variety-id]]}))

(defn mark-all-wines-unverified
  "Mark all wines as unverified for inventory verification"
  []
  (:next.jdbc/update-count (q-one {:update :wines :set {:verified false}})))

;; Sensor reading helpers

(defn create-sensor-reading!
  ([reading] (create-sensor-reading! ds reading))
  ([tx-or-ds reading]
   (jdbc/with-transaction
    [tx tx-or-ds]
    (let [row (sensor-reading->db-row reading)
          inserted (some-> (q-one tx
                                  {:insert-into :sensor_readings
                                   :values [row]
                                   :returning :*})
                           db-sensor-reading->reading)]
      (when-let [temps (:temperatures reading)]
        (let [reading-id (:id inserted)]
          (doseq [[addr temp] temps]
            (q-one tx
                   {:insert-into :sensor_temperatures
                    :values [{:reading_id reading-id
                              :sensor_addr (name addr)
                              :temperature_c (Double/parseDouble (str
                                                                  temp))}]}))))
      inserted))))

(defn list-sensor-readings
  ([] (list-sensor-readings {}))
  ([{:keys [device_id limit]}]
   (->> (q-many (cond-> {:select :*
                         :from :sensor_readings
                         :order-by [[:measured_at :desc]]
                         :limit (min (or limit 100) 500)}
                  device_id (assoc :where [:= :device_id device_id])))
        (map db-sensor-reading->reading)
        vec)))

(defn latest-sensor-reading
  [device-id]
  (some-> (q-one {:select :*
                  :from :sensor_readings
                  :where [:= :device_id device-id]
                  :order-by [[:measured_at :desc]]
                  :limit 1})
          db-sensor-reading->reading))

(defn latest-sensor-readings
  "Return the most recent reading per device, or for a specific device when
  device-id is provided. Results are ordered by device_id ASC."
  ([] (latest-sensor-readings nil))
  ([device-id]
   (let
     [rows
      (if device-id
        (q-many {:select :*
                 :from :sensor_readings
                 :where [:= :device_id device-id]
                 :order-by [[:measured_at :desc]]
                 :limit 1})
        (jdbc/execute!
         ds
         ["SELECT DISTINCT ON (device_id) * FROM sensor_readings WHERE device_id IS NOT NULL ORDER BY device_id ASC, measured_at DESC"]
         db-opts))]
     (->> rows
          (map db-sensor-reading->reading)
          vec))))

(def ^:private bucket->seconds
  {"15m" 900  ;; 15 minutes
   "1h" 3600  ;; 1 hour
   "6h" 21600 ;; 6 hours
   "1d" 86400}) ;; 1 day

(def ^:private series-metrics
  ["humidity_pct" "pressure_hpa" "illuminance_lux" "co2_ppm" "battery_mv"])

(defn sensor-reading-series
  "Return aggregated sensor readings bucketed by the requested interval. Results
  always include :device_id and :bucket_start (ISO string). Metrics include
  avg/min/max per bucket for available numeric fields.
  Temperature aggregation: computes per-sensor averages via sensor_temperatures table
  and returns avg_temperatures as a JSONB map {sensor_key: avg_value}."
  [{:keys [device_id from to bucket tz]}]
  (let
    [raw? (= "raw" bucket)
     bucket-seconds (get bucket->seconds bucket 3600)
     tz (or tz "UTC")
     ;; Buckets line up with the viewer's clock, so a day bucket is a local
     ;; day: floor the local wall-clock time, then turn it back into an
     ;; instant. Flooring the UTC epoch put a US evening's readings on the
     ;; next date's bucket and labelled today's as yesterday. Takes tz
     ;; twice. "raw" makes every reading its own bucket.
     bucket-expr
     (if raw?
       "sr.measured_at"
       (format
        "((to_timestamp(floor(extract(epoch from (sr.measured_at AT TIME ZONE ?))/%d)*%d) AT TIME ZONE 'UTC') AT TIME ZONE ?)"
        bucket-seconds
        bucket-seconds))
     tz-params (if raw? [] [tz tz])
     conditions (cond-> ["1=1"]
                  device_id (conj "sr.device_id = ?")
                  from (conj "sr.measured_at >= ?::timestamptz")
                  to (conj "sr.measured_at <= ?::timestamptz"))
     params (cond-> []
              device_id (conj device_id)
              from (conj from)
              to (conj to))
     where-clause (str/join " AND " conditions)
     stat-columns (str/join ", "
                            (for [metric series-metrics
                                  stat ["avg" "min" "max"]]
                              (str "b." stat "_" metric)))
     aggregates (str/join ", "
                          (for [metric series-metrics
                                stat ["avg" "min" "max"]]
                            (format "%s(%s) AS %s_%s" stat metric stat metric)))
     sql-str
     (str
      "WITH buckets AS ("
      "  SELECT device_id, "
      bucket-expr
      " AS bucket_start, "
      aggregates
      "  FROM sensor_readings sr"
      "  WHERE "
      where-clause
      "  GROUP BY device_id, bucket_start"
      "), temp_agg AS ("
      "  SELECT sr.device_id, "
      bucket-expr
      " AS bucket_start,"
      "    st.sensor_addr,"
      "    AVG(st.temperature_c) AS avg_val,"
      "    MIN(st.temperature_c) AS min_val,"
      "    MAX(st.temperature_c) AS max_val"
      "  FROM sensor_readings sr"
      "  JOIN sensor_temperatures st ON sr.id = st.reading_id"
      "  WHERE "
      where-clause
      "  GROUP BY sr.device_id, bucket_start, st.sensor_addr"
      "), temp_json AS ("
      "  SELECT device_id, bucket_start,"
      "    jsonb_object_agg(sensor_addr, round(avg_val::numeric, 2)) AS avg_temperatures,"
      "    jsonb_object_agg(sensor_addr, round(min_val::numeric, 2)) AS min_temperatures,"
      "    jsonb_object_agg(sensor_addr, round(max_val::numeric, 2)) AS max_temperatures"
      "  FROM temp_agg"
      "  GROUP BY device_id, bucket_start"
      ")"
      " SELECT b.device_id, b.bucket_start,"
      "   t.avg_temperatures, t.min_temperatures, t.max_temperatures, "
      stat-columns
      " FROM buckets b"
      " LEFT JOIN temp_json t ON b.device_id = t.device_id AND b.bucket_start = t.bucket_start"
      " ORDER BY b.bucket_start ASC, b.device_id ASC")
     rows (jdbc/execute! ds
                         (into [sql-str]
                               (concat tz-params params tz-params params))
                         db-opts)]
    (->> rows
         (map (fn [row]
                (cond-> row
                  (:bucket_start row) (update :bucket_start
                                              timestamp->iso-string))))
         vec)))

;; Device provisioning helpers
(defn get-device
  [device-id]
  (some-> (q-one {:select :* :from :devices :where [:= :device_id device-id]})
          db-device->device))

(defn list-devices
  []
  (->> (q-many {:select :*
                :from :devices
                :order-by [[:updated_at :desc] [:created_at :desc]]})
       (map db-device->device)
       vec))

(defn upsert-device-claim!
  [{:keys [device_id claim_code_hash firmware_version capabilities]}]
  (jdbc/with-transaction
   [tx ds]
   (let [existing (q-one tx
                         {:select :*
                          :from :devices
                          :where [:= :device_id device_id]
                          :for [:update]})
         base-row (device->db-device {:device_id device_id
                                      :claim_code_hash claim_code_hash
                                      :firmware_version firmware_version
                                      :capabilities capabilities})
         result (cond (nil? existing)
                      (q-one tx
                             {:insert-into :devices
                              :values [(assoc base-row :status "pending")]
                              :returning :*})
                      (#{"blocked" "active"} (:status existing)) existing
                      :else (q-one tx
                                   {:update :devices
                                    :set (merge base-row
                                                {:status "pending"
                                                 :refresh_token_hash nil
                                                 :token_expires_at nil
                                                 :updated_at [:now]})
                                    :where [:= :device_id device_id]
                                    :returning :*}))]
     (db-device->device result))))

(defn update-device!
  "Generic device update by device_id. Accepts already-cleaned fields."
  [device-id fields]
  (some-> (q-one {:update :devices
                  :set (merge (device->db-device fields) {:updated_at [:now]})
                  :where [:= :device_id device-id]
                  :returning :*})
          db-device->device))

(defn activate-device!
  [{:keys [device_id refresh_token_hash token_expires_at]}]
  (update-device! device_id
                  {:status "active"
                   :refresh_token_hash refresh_token_hash
                   :token_expires_at token_expires_at}))

(defn set-device-refresh-token!
  [{:keys [device_id refresh_token_hash token_expires_at]}]
  (update-device! device_id
                  {:refresh_token_hash refresh_token_hash
                   :token_expires_at token_expires_at
                   :last_seen [:now]}))

(defn block-device!
  [device-id]
  (update-device!
   device-id
   {:status "blocked" :refresh_token_hash nil :token_expires_at nil}))

(defn unblock-device!
  "Move device to pending and clear tokens; used by admin unblock."
  [device-id]
  (update-device!
   device-id
   {:status "pending" :refresh_token_hash nil :token_expires_at nil}))

(defn delete-device! [device-id] (delete-by-id! :devices :device_id device-id))

(defn touch-device!
  "Update last_seen and optionally token_expires_at (when a new access token is
  minted)."
  [device-id & [{:keys [token_expires_at]}]]
  (update-device! device-id
                  (cond-> {:last_seen [:now]}
                    token_expires_at (assoc :token_expires_at
                                            token_expires_at))))

;; Bar: Spirits
(defn- spirit->db-spirit
  [{:keys [purchase_date] :as spirit}]
  (cond-> spirit purchase_date (update :purchase_date ->sql-date)))

(defn get-spirits
  []
  (q-many {:select :* :from :spirits :order-by [[:created_at :desc]]}))

(defn get-spirit [id] (get-by-id :spirits id))

(defn create-spirit! [spirit] (insert! :spirits (spirit->db-spirit spirit)))

(defn update-spirit!
  [id spirit]
  (update-by-id! :spirits
                 id
                 (assoc (spirit->db-spirit spirit) :updated_at [:now])))

(defn delete-spirit! [id] (delete-by-id! :spirits id))

;; Bar: Inventory Items
(defn get-bar-inventory-items
  []
  (q-many {:select :*
           :from :bar_inventory_items
           :order-by [:category :sort_order :name]}))

(def ^:private bar-inventory-columns [:name :category :sort_order :have_it])

(defn update-bar-inventory-item!
  [id fields]
  (update-by-id! :bar_inventory_items
                 id
                 (select-keys fields bar-inventory-columns)))

(defn create-bar-inventory-item!
  [item]
  (insert! :bar_inventory_items (select-keys item bar-inventory-columns)))

(defn delete-bar-inventory-item! [id] (delete-by-id! :bar_inventory_items id))

;; Bar: Cocktail Recipes
(defn- recipe->db-recipe
  [{:keys [ingredients timers tags] :as recipe}]
  (cond-> recipe
    ingredients (update :ingredients ->jsonb)
    timers (update :timers ->jsonb)
    tags (update :tags #(->pg-array %))))

(defn get-cocktail-recipes
  []
  (q-many {:select :* :from :cocktail_recipes :order-by [[:created_at :desc]]}))

(defn get-cocktail-recipe [id] (get-by-id :cocktail_recipes id))

(defn distinct-recipe-tags
  "Distinct, lowercased recipe tags currently in use, sorted. Used to nudge the
  AI extractor toward reusing the existing tag vocabulary."
  []
  (->>
    (jdbc/execute!
     ds
     ["SELECT DISTINCT lower(btrim(t)) AS tag
                        FROM cocktail_recipes, unnest(tags) AS t
                        WHERE btrim(t) <> ''
                        ORDER BY tag"]
     db-opts)
    (mapv :tag)))

(defn create-cocktail-recipe!
  [recipe]
  (insert! :cocktail_recipes (recipe->db-recipe recipe)))

(defn update-cocktail-recipe!
  [id recipe]
  (update-by-id! :cocktail_recipes
                 id
                 (assoc (recipe->db-recipe recipe) :updated_at [:now])))

(defn delete-cocktail-recipe! [id] (delete-by-id! :cocktail_recipes id))

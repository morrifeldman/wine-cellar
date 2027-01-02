(ns wine-cellar.utils.filters
  (:require [clojure.string :as str]
            [reagent.core :as r]
            [wine-cellar.common :as common]
            [wine-cellar.utils.vintage :refer [matches-tasting-window?]]))

;; Text normalization helper for accent-insensitive search
(defn normalize-text
  "Normalize text by removing accents and converting to lowercase for search comparison"
  [text]
  (when text
    (-> (str text)
        (.normalize "NFD") ; Decompose accented characters
        (.replace #"[\u0300-\u036f]" "") ; Remove accent marks
        (str/lower-case))))

(defn normalize-search-term
  "Normalize what was typed in a search box. Phone keyboards add a space after
   a completed word, so spaces around the term are not part of it."
  [text]
  (some-> text
          normalize-text
          str/trim))

;; Filter helper functions
(defn matches-text-search?
  [wine search-term]
  (if (str/blank? search-term)
    true ;; No search term, match all wines
    (let [search-normalized (normalize-search-term search-term)
          ;; Extract grape variety names from the varieties collection
          variety-names (when (:varieties wine) (map :name (:varieties wine)))
          ;; All searchable text fields
          searchable-fields
          [(or (:name wine) "") (or (:producer wine) "") (or (:region wine) "")
           (or (:appellation wine) "") (or (:country wine) "")
           (or (:classification wine) "") (or (:vineyard wine) "")
           (or (:style wine) "") (or (:location wine) "")
           (or (:purveyor wine) "") (or (:purchase_notes wine) "")
           (or (:tasting_window_commentary wine) "") (or (:ai_summary wine) "")]
          ;; Combine text fields with variety names
          all-searchable (concat searchable-fields variety-names)]
      (some #(str/includes? (normalize-text %) search-normalized)
            all-searchable))))

(defn matches-country?
  [wine country]
  (or (nil? country) (= country (:country wine))))

(defn matches-region?
  [wine region]
  (or (nil? region) (= region (:region wine))))

(defn matches-style?
  [wine styles]
  (cond (nil? styles) true
        (and (sequential? styles) (empty? styles)) true
        (sequential? styles) (some #(= % (:style wine)) styles)
        :else (= styles (:style wine))))

(defn matches-variety?
  [wine varieties]
  (cond (nil? varieties) true
        (and (sequential? varieties) (empty? varieties)) true
        (sequential? varieties) (let [names (set (map :name (:varieties wine)))]
                                  (some #(contains? names %) varieties))
        :else (some #(= varieties (:name %)) (:varieties wine))))

(defn matches-price-range?
  [wine price-range]
  (or (nil? price-range)
      (let [price (:price wine)
            [min-price max-price] price-range]
        (and price (>= price min-price) (<= price max-price)))))

(defn parse-location
  "Parse location string like 'F12' into sortable components [column row]"
  [location]
  (when location
    (let [location-str (str/trim (str location))
          matches (re-matches #"^([A-J])(\d+)$" location-str)]
      (if matches
        [(nth matches 1) (js/parseInt (nth matches 2))]
        [location-str 0])))) ;; Fallback for non-standard locations

(defn matches-verification-status?
  [wine verification-filter]
  (case verification-filter
    :unverified-only (not (:verified wine))
    :verified-only (:verified wine)
    nil true ; Show all when no filter selected
    true))

(defn matches-columns?
  [wine selected-columns]
  (if (empty? selected-columns)
    true ; No column filter, show all
    (let [[column _] (parse-location (:location wine))]
      (contains? selected-columns column))))

(defn apply-sorting
  [wines field direction]
  (if field
    (let [sorted
          (sort-by
           (fn [wine]
             (let [val (get wine field)]
               (cond
                 ;; Handle location sorting with proper alphanumeric
                 ;; parsing
                 (= field :location) (let [[column row] (parse-location val)]
                                       [(or column "ZZ") (or row 999)]) ;; Sort
                                                                        ;; unknown
                                                                        ;; locations
                                                                        ;; last
                 ;; Handle nil ratings specifically
                 (and (#{:latest_internal_rating :average_external_rating}
                       field)
                      (nil? val))
                 -1 ;; Sort null ratings last
                 ;; Handle nil vintage specifically for NV wines
                 (and (= field :vintage) (nil? val)) 0 ;; Sort NV wines
                                                       ;; first
                 ;; Handle nil drinking window years
                 (and (#{:drink_from_year :drink_until_year} field) (nil? val))
                 9999 ;; Sort wines without drinking windows last
                 ;; Handle timestamps for date sorting
                 (and (#{:updated_at :created_at :last_activity_at} field) val)
                 (js/Date. val)
                 ;; Handle nil price specifically
                 (and (= field :price) (nil? val)) 999999 ;; Sort wines
                                                          ;; without prices
                                                          ;; last
                 ;; Handle nil alcohol percentage specifically
                 (and (= field :alcohol_percentage) (nil? val)) 999 ;; Sort
                                                                    ;; wines
                                                                    ;; without
                                                                    ;; ABV
                                                                    ;; last
                 (nil? val) "" ;; For other fields, use empty string
                 (number? val) val
                 :else (str/lower-case (str val)))))
           wines)]
      (if (= :desc direction) (reverse sorted) sorted))
    wines))

(defn filters-active?
  "True when any wine filter is set to a non-default value."
  [state]
  (let [{:keys [search country region styles style varieties variety
                tasting-window price-range verification columns out-of-cellar?
                bottle-open?]}
        (:filters state)]
    (boolean (or (not (str/blank? search))
                 country
                 region
                 (seq styles)
                 style
                 (seq varieties)
                 variety
                 price-range
                 tasting-window
                 verification
                 out-of-cellar?
                 bottle-open?
                 (seq columns)))))

;; Main filtering and sorting function
(defn- compute-filtered-sorted-wines
  [{:keys [wines filters sort show-out-of-stock?]}]
  (let [{:keys [search country region styles style varieties variety
                tasting-window price-range verification columns out-of-cellar?
                bottle-open?]}
        filters
        style-values (cond (sequential? styles) styles
                           (some? style) [style]
                           :else styles)
        variety-values (cond (sequential? varieties) varieties
                             (some? variety) [variety]
                             :else varieties)
        {:keys [field direction]} sort]
    (as-> wines w
      ;; Filter out zero-quantity wines if show-out-of-stock? is false
      (if show-out-of-stock? w (filter #(pos? (:quantity %)) w))
      ;; Apply all filters
      (filter #(matches-text-search? % search) w)
      (filter #(matches-country? % country) w)
      (filter #(matches-region? % region) w)
      (filter #(matches-style? % style-values) w)
      (filter #(matches-variety? % variety-values) w)
      (filter #(matches-price-range? % price-range) w)
      (filter #(matches-tasting-window? % tasting-window) w)
      (filter #(matches-verification-status? % verification) w)
      (filter #(matches-columns? % columns) w)
      (if out-of-cellar? (filter #(pos? (common/out-count %)) w) w)
      (if bottle-open? (filter common/bottle-open? w) w)
      ;; Apply sorting
      (apply-sorting w field direction)
      (vec w))))

(defonce ^:private last-filtered (atom nil))

(def ^:private input-keys [:wines :filters :sort :show-out-of-stock?])

(defn filtered-sorted-wines
  "The wines the list shows, filtered and sorted. Several components ask for
   it on each render, so the last result is kept until one of its inputs
   changes. The inputs are read through cursors, so a component that calls
   this during render re-renders when they change, not on every change to
   app-state."
  [app-state]
  (let [inputs (into {} (map (fn [k] [k @(r/cursor app-state [k])])) input-keys)
        [cached-inputs result] @last-filtered]
    (if (and cached-inputs
             (every? #(identical? (get inputs %) (get cached-inputs %))
                     input-keys))
      result
      (let [result (compute-filtered-sorted-wines inputs)]
        (reset! last-filtered [inputs result])
        result))))

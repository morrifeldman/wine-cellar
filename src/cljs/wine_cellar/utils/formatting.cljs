(ns wine-cellar.utils.formatting
  (:require [clojure.string :as str]
            [wine-cellar.common :as common]))

(defn format-date
  [date-string]
  (if (str/blank? date-string)
    ""
    (let [parts (str/split (first (str/split date-string #"T")) #"-")
          year (first parts)
          month (second parts)
          day (last parts)]
      (str month "/" day "/" year))))

(defn format-date-iso
  [date-string]
  (if (str/blank? date-string)
    ""
    (let [parts (str/split (first (str/split date-string #"T")) #"-")
          year (first parts)
          month (second parts)
          day (last parts)]
      (str year "-" month "-" day))))

(defn days-ago-iso
  "The date n days ago as a YYYY-MM-DD string in local time."
  [n]
  (let [d (doto (js/Date.) (as-> d (.setDate d (- (.getDate d) n))))
        pad (fn [n] (if (< n 10) (str "0" n) (str n)))]
    (str (.getFullYear d)
         "-" (pad (inc (.getMonth d)))
         "-" (pad (.getDate d)))))

(defn today-iso
  "Today's date as a YYYY-MM-DD string in local time."
  []
  (days-ago-iso 0))

;; Data transformation helpers
(defn unique-countries
  [classifications]
  (->> classifications
       (map :country)
       distinct
       sort))

(defn regions-for-country
  [classifications country]
  (->> classifications
       (filter #(= country (:country %)))
       (map :region)
       distinct
       sort))

(defn appellations-for-region
  [classifications country region]
  (->> classifications
       (filter #(and (= country (:country %)) (= region (:region %))))
       (map :appellation)
       (remove nil?)
       distinct
       sort))

(defn vineyards-for-region [_classifications _country _region] [])

(defn classifications-for-appellation
  [classifications country region appellation]
  (->> classifications
       (filter #(and (= country (:country %))
                     (= region (:region %))
                     (= appellation (:appellation %))))
       (map :classification)
       (remove nil?)
       distinct
       sort))

(defn designations-for-classification
  [_classifications _country _region _appellation _classification]
  (sort common/wine-designations))

(defn unique-purveyors
  "Returns a sorted list of unique purveyors from the wines collection"
  [wines]
  (->> wines
       (map :purveyor)
       (remove nil?)
       (remove str/blank?)
       distinct
       sort))

(defn unique-varieties
  "Returns a sorted list of unique variety names from the wines collection"
  [wines]
  (->> wines
       (mapcat :varieties)
       (map :name)
       (remove nil?)
       (remove str/blank?)
       distinct
       sort))

(defn valid-name-producer?
  [wine]
  (or (not (str/blank? (:name wine))) (not (str/blank? (:producer wine)))))

(defn join-meta
  "Card metadata as one line: the present parts, joined with a middle dot."
  [parts]
  (->> parts
       (remove #(or (nil? %) (and (string? %) (str/blank? %))))
       (str/join " · ")))

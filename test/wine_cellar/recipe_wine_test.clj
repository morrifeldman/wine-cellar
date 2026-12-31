(ns wine-cellar.recipe-wine-test
  (:require [clojure.test :refer [deftest is testing]]
            [wine-cellar.common :as common]
            [wine-cellar.recipe-wine :as recipe-wine]))

(defn- label [ingredient] (:label (recipe-wine/wine-ingredient ingredient)))

(deftest wine-ingredients
  (doseq [[ingredient expected] {"Champagne" "Sparkling"
                                 "chilled prosecco, to top" "Sparkling"
                                 "dry sparkling wine" "Sparkling"
                                 "sparkling white wine" "Sparkling"
                                 "Crémant" "Sparkling"
                                 "prosecco or soda water" "Sparkling"
                                 "soda water (or sparkling wine)" "Sparkling"
                                 "sparkling rosé" "Rosé Sparkling"
                                 "rosé Champagne" "Rosé Sparkling"
                                 "Lambrusco" "Red Sparkling"
                                 "dry red wine" "Red"
                                 "Malbec" "Red"
                                 "white wine" "White"
                                 "Rosé" "Rosé"
                                 "orange wine" "Orange"
                                 "tawny port" "Fortified"
                                 "fino sherry" "Fortified"
                                 "Sauternes" "Dessert"
                                 "wine" "Wine"}]
    (is (= expected (label ingredient)) ingredient)))

(deftest not-wine-ingredients
  (doseq [ingredient ["white wine vinegar" "red wine syrup" "sherry vinegar"
                      "champagne vinegar" "sparkling water" "sparkling cider"
                      "port cask bourbon" "sweet vermouth" "rose water"
                      "rose petals" "cherry" "ginger wine" "Sake (rice wine)"
                      "grape juice" "orange" "manzanilla olives" "Cognac"
                      "Champagne cognac" "" nil]]
    (is (nil? (label ingredient)) (pr-str ingredient))))

(deftest styles-exist-in-the-cellar
  (doseq [ingredient ["champagne" "sparkling rosé" "lambrusco" "red wine"
                      "white wine" "rosé" "orange wine" "port" "sauternes"]
          style (:styles (recipe-wine/wine-ingredient ingredient))]
    (is (contains? common/wine-styles style))))

(deftest cellar-count
  (let [wines [{:style "Sparkling" :quantity 2} {:style "Sparkling" :quantity 0}
               {:style "Red" :quantity 3} {:style "Red" :quantity nil}]
        in-cellar #(recipe-wine/cellar-count wines
                                             (recipe-wine/wine-ingredient %))]
    (is (= 2 (in-cellar "champagne")))
    (is (= 0 (in-cellar "port")))
    (testing "unspecified wine counts every bottle"
      (is (= 5 (in-cellar "wine"))))))

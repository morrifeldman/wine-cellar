(ns wine-cellar.nav
  (:require [clojure.string :as str]
            [reitit.frontend :as rf]
            [reitit.frontend.easy :as rfe]))

(def routes
  [["/" {:name ::wines}] ["/wine/:id" {:name ::wine-detail}]
   ["/add-wine" {:name ::add-wine}] ["/insights" {:name ::insights}]
   ["/grape-varieties" {:name ::grape-varieties}]
   ["/classifications" {:name ::classifications}] ["/sensors" {:name ::sensors}]
   ["/devices" {:name ::devices}] ["/blind-tastings" {:name ::blind-tastings}]
   ["/admin/sql" {:name ::admin-sql}] ["/bar" {:name ::bar}]
   ["/bar/recipes" {:name ::bar-recipes}]
   ["/bar/recipes/:id" {:name ::bar-recipe}]
   ["/bar/spirits" {:name ::bar-spirits}]
   ["/bar/spirits/:id" {:name ::bar-spirit}]
   ["/bar/inventory" {:name ::bar-inventory}]])

;; Back closes a modal and leaves a wine's page, but only works when the
;; entry behind is one of the app's own. Opened from a link, a new tab or a
;; reload, the entry behind belongs to another page load (or another site),
;; and Back would leave the app. So every entry the app pushes is marked in
;; history.state with this page load's id and its depth (how many of this
;; load's entries are behind it), and modal entries with the modal's name.

(defonce ^:private page-load (str (random-uuid)))

(defn- own-entry
  "history.state of the current entry when this page load pushed it"
  []
  (let [state (.-state js/history)]
    (when (and state (= page-load (.-pageLoad state))) state)))

(defn- current-location
  []
  (str (.-pathname js/location) (.-search js/location)))

(defonce ^:private settled-location (atom nil))

(defn remember-location!
  "Note where the app has settled, mark included, for undo-back!"
  []
  (reset! settled-location [(current-location) (.-state js/history)]))

(defn- push!
  "Call push, which pushes an entry, and mark the new entry as this page
   load's own"
  ([push] (push! push nil))
  ([push modal]
   (let [depth (or (some-> (own-entry)
                           .-depth)
                   0)]
     (push)
     (.replaceState js/history
                    #js {:pageLoad page-load
                         :depth (inc depth)
                         :modal (some-> modal
                                        name)}
                    "")
     ;; the navigation remembered the entry before it was marked
     (remember-location!))))

(defn- keeping-mark
  "Call replace, which replaces the current entry, and keep the entry's
   mark: the browser would drop it, and the entry is still where it was"
  [replace]
  (let [state (.-state js/history)]
    (replace)
    (.replaceState js/history state "")))

(defn- push-state! [& args] (push! #(apply rfe/push-state args)))

(defn- replace-state! [& args] (keeping-mark #(apply rfe/replace-state args)))

(defn can-go-back?
  "Whether Back returns to a page of this page load, rather than leaving it"
  []
  (pos? (or (some-> (own-entry)
                    .-depth)
            0)))

(defn go-wines! [] (push-state! ::wines))
(defn- query-param
  [param]
  (.get (js/URLSearchParams. (.-search js/location)) (name param)))

(defn go-wine-detail!
  "Open a wine's page. The checked wines come along in the URL, so the chat
   there still knows which wines the list was narrowed to."
  [id]
  (push-state! ::wine-detail
               {:id id}
               (when-let [selected (query-param :selected)]
                 {:selected selected})))
(defn go-add-wine! [] (push-state! ::add-wine))
(defn go-insights! [] (push-state! ::insights))
(defn go-grape-varieties! [] (push-state! ::grape-varieties))
(defn go-classifications! [] (push-state! ::classifications))
(defn go-sensors! [] (push-state! ::sensors))
(defn go-devices! [] (push-state! ::devices))
(defn go-blind-tastings! [] (push-state! ::blind-tastings))
(defn go-admin-sql! [] (push-state! ::admin-sql))
(defn go-bar! [] (push-state! ::bar))
(defn go-bar-recipes! [] (push-state! ::bar-recipes))
(defn go-bar-recipe! [id] (push-state! ::bar-recipe {:id id}))
(defn go-bar-spirits! [] (push-state! ::bar-spirits))
(defn go-bar-spirit! [id] (push-state! ::bar-spirit {:id id}))
(defn go-bar-inventory! [] (push-state! ::bar-inventory))
(defn replace-wines! [] (replace-state! ::wines))

(defn close-bar-recipe!
  "Collapse an open recipe back to the list. Replaces rather than pushes: the
   entry being left is the one that named the recipe, so there is nothing worth
   keeping, and Back still reaches whatever came before the recipe."
  []
  (replace-state! ::bar-recipes))

(defn close-bar-spirit!
  "Collapse an open spirit back to the list, replacing its entry the same way
   `close-bar-recipe!` does."
  []
  (replace-state! ::bar-spirits))

(defn go-bar-spirit-category!
  "Show the Spirits tab narrowed to a category, and to a subcategory when one is
   named."
  [category subcategory]
  (push-state! ::bar-spirits
               nil
               (cond-> {:category category}
                 (seq subcategory) (assoc :subcategory subcategory))))

(defn go-bar-inventory-items!
  "Show the Ingredients tab with the given items marked, so an ingredient's stock
   can be corrected where it lives."
  [ids]
  (push-state! ::bar-inventory
               nil
               (when (seq ids) {:highlight (str/join "," ids)})))

(defn go-selected-wines!
  "Show the wine list narrowed to the given ids."
  [ids]
  (push-state! ::wines nil {:selected (str/join "," ids) :only "selected"}))

(defn set-selected-wines!
  "Put the hand-checked wines in the URL, so a reload, or a trip into a wine and
   back, finds the same boxes ticked. Replaces rather than pushes: ticking a box
   isn't a place to return to, and pushing would make Back undo clicks one at a
   time. The ids are sorted so the same set of wines always reads the same way."
  [ids]
  (keeping-mark #(rfe/set-query
                  (fn [q]
                    (if (seq ids)
                      (assoc q :selected (str/join "," (sort ids)))
                      ;; With nothing selected there is nothing for the
                      ;; selected-only view to show, so it goes too.
                      (dissoc q :selected :only)))
                  {:replace true})))

(defn show-only-selected!
  "Narrow the wine list to the checked wines, or widen it again."
  [show?]
  (keeping-mark #(rfe/set-query
                  (fn [q]
                    (if show? (assoc q :only "selected") (dissoc q :only)))
                  {:replace true})))

(defn back!
  "Go Back, or to the wine list when Back would leave the app (the page was
   opened from a link, a new tab or a reload)"
  []
  (if (can-go-back?)
    (.back js/history)
    ;; the checked wines come along, as they do into a wine's page
    (push-state! ::wines
                 nil
                 (when-let [selected (query-param :selected)]
                   {:selected selected}))))

(defn modal-in-url?
  "Whether the current URL names this modal"
  [param]
  (some? (query-param param)))

(defn close-modal!
  "Close the modal the URL names. Back, when the app opened it in this page
   load, so the entry goes and Forward can reopen it; otherwise (the page
   was loaded with the modal open) drop it from the URL in place, since Back
   would leave the app."
  [param]
  (if (and (can-go-back?)
           (= (name param)
              (some-> (own-entry)
                      .-modal)))
    (.back js/history)
    (keeping-mark #(rfe/set-query (fn [q] (dissoc q param)) {:replace true}))))

(defn open-modal!
  "Open a modal by naming it in the current route's query string, so Back closes
   just that modal and a reload opens it again."
  ([param] (open-modal! param 1))
  ([param value]
   ;; Asking again for the modal the URL already names would stack a second
   ;; identical entry, and then one Back wouldn't close it.
   (let [value (str value)]
     (when-not (= value (query-param param))
       (push! #(rfe/set-query (fn [q] (assoc q param value))) param)))))

(defn forget-modal!
  "Drop a modal's query param without telling the router — the app already left
   the state that param describes."
  [param]
  (.replaceState js/history
                 (.-state js/history)
                 ""
                 (rf/set-query-params (current-location) #(dissoc % param))))

(defn forget-bar-highlight!
  "Drop the Ingredients highlight from the URL once the item it pointed at has
   been acted on — the trail has been followed, so Back shouldn't light it up again."
  []
  (forget-modal! :highlight))


(defn undo-back!
  "Put back the entry a Back press popped, for when the app refuses to leave the
   screen (an unsaved form). Without it the browser stack would sit one entry
   shallower than what's on screen and swallow the next Back."
  []
  (when-let [[location state] @settled-location]
    (.pushState js/history state "" location)))

(ns wine-cellar.views.components.text-field
  "A drop-in for reagent-mui's text-field that keeps typing smooth on phones.

   reagent-mui hands a :value text field to Reagent's controlled-input code,
   which re-renders a frame later and then writes the value back into the DOM
   node. While an Android keyboard is composing a word (the underlined text it
   offers suggestions for), that write cancels and restarts the composition, so
   typing lags, suggestions reset and letters double up.

   This version never passes :value to the input. The browser owns the text;
   :on-change still fires on every keystroke with the event, so callers keep
   their atoms, validation and enabled-buttons as before. A :value that differs
   from what the field last reported came from outside (a clear button, a
   reset) and is put into the field: written straight in while the field has
   focus, by remounting it otherwise, so MUI's label sits right for the text."
  (:require [reagent.core :as r]
            [reagent-mui.material.text-field :as mui-text-field]))

(def ^:private text-types #{nil "text" "search" "email" "url" "tel"})

(defn- as-text [v] (if (nil? v) "" (str v)))

(defn- browser-owned-text-field
  [props & children]
  (r/with-let [node (atom nil) reported (atom nil) generation (atom 0)
               caller-ref (atom nil) set-node!
               (fn [el] (reset! node el) (when-let [f @caller-ref] (f el)))]
              (let [value (as-text (:value props))
                    el @node
                    on-change (or (:on-change props) (:onChange props))]
                (when (not= value @reported)
                  (reset! reported value)
                  (when (and el (not= value (.-value el)))
                    (if (identical? el (.-activeElement js/document))
                      (set! (.-value el) value)
                      (swap! generation inc))))
                (reset! caller-ref (let [f (:inputRef props)] (when (fn? f) f)))
                (into [mui-text-field/text-field
                       (-> props
                           (dissoc :value :on-change :onChange :inputRef)
                           (assoc :key @generation
                                  :defaultValue value
                                  :inputRef set-node!
                                  :onChange
                                  (fn [e]
                                    (reset! reported (.. e -target -value))
                                    (when on-change (on-change e)))))]
                      children))))

(defn text-field
  "reagent-mui's text-field, with text inputs that have a :value handed to
   browser-owned-text-field. Selects, number and date inputs, and fields
   without a :value (uncontrolled, or driven by an Autocomplete) pass through
   unchanged."
  [props & children]
  (if (and (contains? props :value)
           (not (:select props))
           (contains? text-types (:type props)))
    (into [browser-owned-text-field props] children)
    (into [mui-text-field/text-field props] children)))

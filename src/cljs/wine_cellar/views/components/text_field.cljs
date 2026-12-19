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
   reset, a message picked for editing) and is put into the field after the
   render, as typing would put it there, so MUI's label makes way for the text
   and the node stays the same one, focus included."
  (:require [reagent.core :as r]
            [reagent-mui.material.text-field :as mui-text-field]))

(def ^:private text-types #{nil "text" "search" "email" "url" "tel"})

(defn- as-text [v] (if (nil? v) "" (str v)))

(defn- write-value!
  "Set the node's text through the native setter and fire an input event:
   React then runs the field's onChange, and MUI updates its filled state.
   A plain (set! (.-value el) ...) would leave MUI thinking the field empty."
  [el value]
  (let [proto (if (instance? js/HTMLTextAreaElement el)
                (.-prototype js/HTMLTextAreaElement)
                (.-prototype js/HTMLInputElement))
        setter (.-set (js/Object.getOwnPropertyDescriptor proto "value"))]
    (.call setter el value)
    (.dispatchEvent el (js/Event. "input" #js {:bubbles true}))))

(defn- browser-owned-text-field
  [props & children]
  (r/with-let
   [node (atom nil) reported (atom nil) writing? (atom false)
    ;; React would copy a changed defaultValue into an untouched
    ;; input behind MUI's back, so only the first one is given
    initial (as-text (:value props)) caller-ref (atom nil) set-node!
    (fn [el] (reset! node el) (when-let [f @caller-ref] (f el)))]
   (let [value (as-text (:value props))
         on-change (or (:on-change props) (:onChange props))]
     (when (not= value @reported)
       (reset! reported value)
       (r/after-render
        #(when-let [el @node]
           ;; skip if typing has moved on since this render
           (when (and (= value @reported) (not= value (.-value el)))
             ;; the caller already has this value; don't hand
             ;; it back as if it were typed
             (reset! writing? true)
             (try (write-value! el value) (finally (reset! writing? false)))))))
     (reset! caller-ref (let [f (:inputRef props)] (when (fn? f) f)))
     (into [mui-text-field/text-field
            (-> props
                (dissoc :value :on-change :onChange :inputRef)
                (assoc :defaultValue initial
                       :inputRef set-node!
                       :onChange (fn [e]
                                   (reset! reported (.. e -target -value))
                                   (when (and on-change (not @writing?))
                                     (on-change e)))))]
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

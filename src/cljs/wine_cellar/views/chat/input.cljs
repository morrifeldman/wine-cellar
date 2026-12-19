(ns wine-cellar.views.chat.input
  (:require [reagent.core :as r]
            [reagent-mui.material.button :refer [button]]
            [reagent-mui.material.box :refer [box]]
            [reagent-mui.material.icon-button :refer [icon-button]]
            [reagent-mui.material.tooltip :refer [tooltip]]
            [wine-cellar.views.components.text-field :as mui-text-field]
            [reagent-mui.material.circular-progress :refer [circular-progress]]
            [reagent-mui.icons.send :refer [send]]
            [reagent-mui.icons.camera-alt :refer [camera-alt]]
            [reagent-mui.icons.photo-library :refer [photo-library]]
            [wine-cellar.views.chat.utils :as chat-utils :refer
             [handle-clipboard-image handle-paste-event unanswered-question?]]
            [wine-cellar.views.chat.message :refer [attached-image-preview]]
            [wine-cellar.views.components.ai-provider-toggle :as ai-toggle]))

(defn use-edit-state
  [app-state messages]
  (let [editing-message-id (r/atom nil)
        original-messages (r/atom nil)]
    {:editing-message-id editing-message-id
     :handle-edit
     (fn [message-id message-text message-ref]
       (reset! editing-message-id message-id)
       (let [text (or message-text "")
             current @messages
             message-idx (->> current
                              (keep-indexed (fn [idx message]
                                              (when (= (:id message) message-id)
                                                idx)))
                              first)
             truncated (if (some? message-idx)
                         (conj (vec (take message-idx current))
                               (assoc (nth current message-idx) :text text))
                         current)]
         (reset! original-messages current)
         (swap! app-state assoc-in [:chat :draft-message] text)
         (when (and (some? message-idx) (< (inc message-idx) (count current)))
           (reset! messages truncated))
         (when-let [el @message-ref] (.focus el))))
     :handle-cancel (fn []
                      (when-let [original @original-messages]
                        (reset! messages original))
                      (reset! original-messages nil)
                      (reset! editing-message-id nil)
                      (swap! app-state update :chat dissoc :draft-message))
     :handle-commit #(reset! original-messages nil)
     :is-editing? #(some? @editing-message-id)}))

(defn- send-draft!
  "Send what's in the box — or, with an empty box, the attached image or the
   unanswered question — then clear it"
  [app-state on-send attached-image]
  (let [msg (or (get-in @app-state [:chat :draft-message]) "")]
    (when (or (seq msg) @attached-image (unanswered-question? @app-state))
      (on-send msg)
      (swap! app-state update :chat dissoc :draft-message))))

(defn- sending-buttons
  [on-cancel-request]
  [:<>
   [button
    {:variant "outlined"
     :color "error"
     :size "small"
     :on-click on-cancel-request
     :sx {:minWidth "60px"}} "Stop"]
   [button
    {:variant "contained"
     :disabled true
     :sx {:minWidth "60px" :px 1}
     :startIcon (r/as-element [circular-progress
                               {:size 14 :sx {:color "secondary.light"}}])}
    [box {:sx {:color "text.disabled" :fontWeight "600" :fontSize "0.8rem"}}
     "Sending..."]]])

(defn- idle-buttons
  [on-send app-state on-image-capture attached-image is-mobile? trigger-upload]
  [:<>
   (when is-mobile?
     [tooltip {:title "Take photo"}
      [icon-button
       {:size "small" :color "inherit" :on-click #(on-image-capture nil)}
       [camera-alt]]])
   (if is-mobile?
     [tooltip {:title "Upload photo"}
      [icon-button {:size "small" :color "inherit" :on-click trigger-upload}
       [photo-library]]]
     [button
      {:variant "outlined"
       :size "small"
       :startIcon (r/as-element [photo-library {:size 14}])
       :on-click trigger-upload
       :sx {:minWidth "100px"}} "Upload"])
   [icon-button
    {:color "primary"
     :variant "contained"
     :on-click #(send-draft! app-state on-send attached-image)} [send]]])

(defn- chat-input-actions
  [disabled? on-send app-state on-image-capture on-cancel-request
   attached-image]
  (fn [& _]
    (let [is-mobile? (and js/navigator.maxTouchPoints
                          (> js/navigator.maxTouchPoints 0))
          trigger-upload #(when-let [el (js/document.getElementById
                                         "photo-picker-input")]
                            (.click el))]
      [box
       {:sx {:display "flex"
             :justify-content "flex-end"
             :align-items "center"
             :gap 1
             :flex-wrap "nowrap"}}
       [:input
        {:type "file"
         :accept "image/*"
         :style {:display "none"}
         :id "photo-picker-input"
         :on-change #(when-let [file (-> %
                                         .-target
                                         .-files
                                         (aget 0))]
                       (handle-clipboard-image file attached-image))}]
       [box {:sx {:display "flex" :gap 1 :mr "auto"}}
        [ai-toggle/provider-toggle-button app-state]
        [ai-toggle/effort-toggle-button app-state]]
       (if @disabled?
         [sending-buttons on-cancel-request]
         [idle-buttons on-send app-state on-image-capture attached-image
          is-mobile? trigger-upload])])))

(defn- message-field
  "The message box. Its text lives in [:chat :draft-message], so it survives
   closing the chat; only this component reads it while you type"
  [app-state message-ref on-send disabled? attached-image]
  [mui-text-field/text-field
   {:multiline true
    :rows 5
    :fullWidth true
    :variant "outlined"
    :size "small"
    :margin "dense"
    :value (or @(r/cursor app-state [:chat :draft-message]) "")
    :on-change
    #(swap! app-state assoc-in [:chat :draft-message] (.. % -target -value))
    ;; for focusing the box when a message is picked for editing
    :inputRef #(reset! message-ref %)
    :sx {"& .MuiOutlinedInput-root"
         {:backgroundColor "background.default" :border "none" :borderRadius 2}}
    :placeholder
    (cond @attached-image "Add a message to go with your image..."
          (unanswered-question?
           {:chat {:messages @(r/cursor app-state [:chat :messages])}})
          "Press Send to ask again, or type a new message..."
          :else (if (chat-utils/mobile?)
                  "Type your message here..."
                  "Type your message here... (or paste a screenshot)"))
    :disabled @disabled?
    :on-key-down (fn [e]
                   (when (and (= (.-key e) "Enter")
                              (not (.-shiftKey e))
                              (not (chat-utils/mobile?)))
                     (.preventDefault e)
                     (send-draft! app-state on-send attached-image)))
    :on-paste #(handle-paste-event % attached-image)}])

(defn chat-input
  "Chat input field with send button and camera button"
  [message-ref on-send disabled? reset-key app-state on-image-capture
   attached-image on-image-remove on-cancel-request]
  (let [has-image? @attached-image
        container-ref (r/atom nil)]
    (when has-image?
      (js/setTimeout #(when @container-ref
                        (.scrollIntoView @container-ref
                                         #js {:behavior "smooth"
                                              :block "nearest"}))
                     100))
    [box
     {:key reset-key
      :sx {:display "flex" :flex-direction "column" :gap 1 :mt 2}
      :ref #(reset! container-ref %)}
     (when has-image? [attached-image-preview has-image? on-image-remove])
     [message-field app-state message-ref on-send disabled? attached-image]
     [chat-input-actions disabled? on-send app-state on-image-capture
      on-cancel-request attached-image]]))

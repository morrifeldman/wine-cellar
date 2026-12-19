#!/usr/bin/env bb

;; Evaluate one expression in a running nREPL and print what it prints and
;; returns. Errors go to stderr and exit 1, so callers can't mistake a throw
;; for an empty result.
;;
;;   bb scripts/repl_client.clj '(expr)'                       ; backend
;;   REPL_PORT_FILE=.shadow-cljs/nrepl.port REPL_CLJS_BUILD=app \
;;     bb scripts/repl_client.clj '(cljs-expr)'                ; frontend

(require '[bencode.core :as b] '[clojure.string :as str])

(defn- decode
  [x]
  (cond (bytes? x) (String. ^bytes x "UTF-8")
        (sequential? x) (mapv decode x)
        :else x))

(defn- eval-remote
  "Sends code to the nREPL on port, printing its output and errors, and its
  values when print-values?, as they arrive. Returns true when it ran without
  an error."
  [port code print-values?]
  (with-open [socket (java.net.Socket. "localhost" (int port))]
    (let [out (.getOutputStream socket)
          in (java.io.PushbackInputStream. (.getInputStream socket))]
      (b/write-bencode out {"op" "eval" "code" code "id" "1"})
      (loop [ok? true]
        (let [msg (update-keys (update-vals (b/read-bencode in) decode) keyword)
              {:keys [out err value ex status]} msg
              status (set status)
              ok? (and ok? (not ex) (not (status "eval-error")))]
          (when out (print out) (flush))
          (when err
            (binding [*out* *err*]
              (print err)
              (flush)))
          (when (and value print-values?) (println value))
          (if (status "done") ok? (recur ok?)))))))

(defn- cljs-wrapper
  "A backend expression that evaluates expr in the shadow-cljs build and
  prints its results. It throws on failure, since cljs-eval reports errors in
  its result rather than throwing."
  [build expr]
  (format
   "(let [r ((requiring-resolve 'shadow.cljs.devtools.api/cljs-eval) %s %s {})
          problem (or (:read-ex r) (:ex r))
          ;; a runtime throw comes back as this result, its message in :err
          thrown? (some #{\":repl/exception!\"} (:results r))]
      (some-> (:out r) not-empty print)
      (run! println (remove #{\":repl/exception!\"} (:results r)))
      (when (seq (:err r))
        (binding [*out* *err*] (println (clojure.string/trim (:err r)))))
      (when (or problem thrown? (and (empty? (:results r)) (seq (:err r))))
        (throw (ex-info (str \"CLJS evaluation failed\"
                             (some->> problem ex-message (str \": \")))
                        {}))))"
   (keyword build)
   (pr-str expr)))

(let [port-file (or (System/getenv "REPL_PORT_FILE") ".nrepl-port")
      cljs-build (System/getenv "REPL_CLJS_BUILD")
      expr (first *command-line-args*)
      port (try (parse-long (str/trim (slurp port-file)))
                (catch Exception _ nil))]
  (cond (not expr) (do (println
                        "Usage: [REPL_PORT_FILE=...] [REPL_CLJS_BUILD=...]"
                        "bb repl_client.clj '<expr>'")
                       (System/exit 1))
        (not port) (do (binding [*out* *err*]
                         (println "Error: Port file not found or invalid:"
                                  port-file))
                       (System/exit 1))
        :else (System/exit
               (try
                 (if (if cljs-build
                       (eval-remote port (cljs-wrapper cljs-build expr) false)
                       (eval-remote port expr true))
                   0
                   1)
                 (catch java.net.ConnectException _
                   (binding [*out* *err*]
                     (println "Error: no nREPL on port" port
                              "- is the dev stack up? (port from" (str port-file
                                                                       ")")))
                   1)))))

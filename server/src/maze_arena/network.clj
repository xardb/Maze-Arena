(ns maze-arena.network
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [maze-arena.protocol :as protocol]
            [maze-arena.state :as state])
  (:import [java.io BufferedInputStream BufferedWriter IOException]
           [java.net ServerSocket Socket SocketException]
           [java.util.concurrent ArrayBlockingQueue Executors TimeUnit]))

(defn- close-socket! [^Socket socket]
  (try (.close socket) (catch IOException _)))

(defn- enqueue! [{:keys [^ArrayBlockingQueue queue socket closing?]} message]
  (when-not @closing?
    (when-not (.offer queue message)
      ;; A stalled connection has a finite backlog of complete messages.
      (when (compare-and-set! closing? false true)
        (.clear queue)
        (.offer queue :done)
        (future (close-socket! socket))))))

(defn- write-messages! [{:keys [socket ^ArrayBlockingQueue queue]}]
  (try
    (with-open [^BufferedWriter writer (io/writer socket :encoding "UTF-8")]
      (loop []
        (let [message (.take queue)]
          (when-not (= :done message)
            (doseq [line message]
              (.write writer ^String line)
              (.write writer "\n"))
            (.flush writer)
            (recur)))))
    (catch IOException _)
    (finally (close-socket! socket))))

(defn- broadcast! [sessions message]
  (doseq [session (vals @sessions)]
    (enqueue! session message)))

(defn- change-world! [world action]
  (dosync
    (let [before @world
          result (action)]
      (when (not= before @world)
        (alter world update :revision inc))
      {:before before :after @world :result result})))

(defn- publish! [sessions {:keys [before after result]} now-ms]
  (when (not= (:revision before) (:revision after))
    (let [message (if (not= (:round before) (:round after))
                    (conj (pop (protocol/snapshot after now-ms))
                          (str "Событие Раунд " (:round after) " начался")
                          "Конец состояния")
                    (protocol/update-block before after now-ms (:events result)))]
      (broadcast! sessions message)
      (doseq [line message
              :when (and (str/starts-with? line "Событие ")
                         (not (str/includes? line " переместился в ")))]
        (println (str "[" now-ms " мс] " line))))))

(defn- advance-phase! [{:keys [world sessions]} now-ms]
  (publish! sessions (change-world! world #(state/advance-phase! world now-ms)) now-ms))

(defn- enqueue-error! [session error]
  (enqueue! session [(protocol/error-line error)]))

(defn- join! [{:keys [lock world sessions clock] :as game} session {:keys [type name role]}]
  (locking lock
    (if (= :join type)
      (let [now-ms (clock)]
        (advance-phase! game now-ms)
        (let [{:keys [result after] :as change}
              (change-world! world
                             #(let [result (state/register! world name role)]
                                (when (= :ok result) (state/advance-phase! world now-ms))
                                result))]
          (if (= :ok result)
            (do
              (publish! sessions change now-ms)
              (enqueue! session (into [(str "Подключён " name)]
                                      (protocol/snapshot after now-ms)))
              (swap! sessions assoc (:socket session) session)
              name)
            (enqueue-error! session result))))
      (enqueue-error! session (if (= :format type) :format :not-joined)))))

(defn- disconnect! [{:keys [lock world sessions clock] :as game} session name]
  (locking lock
    (let [socket (:socket session)]
      (when (contains? @sessions socket)
        (let [now-ms (clock)]
          (advance-phase! game now-ms)
          (swap! sessions dissoc socket)
          (let [change (change-world! world #(do (state/unregister! world name)
                                                 (state/advance-phase! world now-ms)))]
            (publish! sessions change now-ms)))))))

(defn- command! [{:keys [lock world sessions clock] :as game} session name
                 {:keys [type direction item target]}]
  (locking lock
    (let [now-ms (clock)]
      (advance-phase! game now-ms)
      (case type
        :join (enqueue-error! session :already-joined)
        :snapshot (enqueue! session (protocol/snapshot @world now-ms))
        :help (enqueue! session protocol/help-block)
        :quit (do (disconnect! game session name)
                  (enqueue! session ["До свидания"]))
        (:move :use-item)
        (let [action (case type
                       :move #(state/move-with-events! world name direction now-ms)
                       :use-item #(state/use-item! world name item target now-ms))
              {:keys [result after] :as change} (change-world! world action)]
          (if (map? result)
            (do (publish! sessions change now-ms)
                (enqueue! session [(str "Команда выполнена " (:revision after))]))
            (enqueue-error! session result)))
        (enqueue-error! session type)))))

(defn- handle-client! [game ^Socket socket]
  (let [session {:socket socket :queue (ArrayBlockingQueue. 128) :closing? (atom false)}
        sender (future (write-messages! session))]
    (try
      (let [input (BufferedInputStream. (.getInputStream socket))]
        (when-let [line (protocol/read-command input)]
          (if (= :format line)
            (enqueue-error! session :format)
            (when-let [name (join! game session (protocol/parse-command line))]
              (try
                (loop []
                  (when-let [line (protocol/read-command input)]
                    (if (= :format line)
                      (enqueue-error! session :format)
                      (let [command (protocol/parse-command line)]
                        (command! game session name command)
                        (when-not (= :quit (:type command))
                          (recur))))))
                (finally (disconnect! game session name)))))))
      (catch IOException _)
      (finally
        (enqueue! session :done)
        (when (= :timeout (deref sender 2000 :timeout))
          (close-socket! socket)
          (future-cancel sender))))))

(defn- tick! [{:keys [lock sessions clock last-time] :as game}]
  (locking lock
    (let [now-ms (clock)]
      (advance-phase! game now-ms)
      (when (>= (- now-ms @last-time) 1000)
        (reset! last-time now-ms)
        (broadcast! sessions [(str "Время " now-ms)])))))

(defn serve! [^ServerSocket server clock]
  (let [game {:lock (Object.) :world (state/new-state) :sessions (atom {})
              :clock clock :last-time (atom 0)}
        sockets (atom #{})
        timer (Executors/newSingleThreadScheduledExecutor)]
    (.scheduleAtFixedRate timer ^Runnable #(tick! game) 0 50 TimeUnit/MILLISECONDS)
    (try
      (while (not (.isClosed server))
        (let [socket (.accept server)]
          (swap! sockets conj socket)
          (future
            (try (handle-client! game socket)
                 (finally (swap! sockets disj socket))))))
      (catch SocketException error
        (when-not (.isClosed server) (throw error)))
      (finally
        (.shutdownNow timer)
        (doseq [socket @sockets]
          (close-socket! socket))))))

(defn start-server [port]
  (let [started (System/nanoTime)]
    (with-open [server (ServerSocket. port)]
      (println "Server listening on port" (.getLocalPort server))
      (serve! server #(quot (- (System/nanoTime) started) 1000000)))))

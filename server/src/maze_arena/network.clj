(ns maze-arena.network
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [maze-arena.state :as state])
  (:import [java.net ServerSocket]
           [java.io IOException]))

(defn- send-line! [writer line]
  (.write writer (str line "\n"))
  (.flush writer))

(defn- join-command? [line]
  (re-matches #"(?iu)подключись(?:[ \t].*)?" (str/trim line)))

(defn- parse-join [line]
  (when-let [[_ role name]
             (re-matches #"(?iu:подключись[ \t]+как[ \t]+(игрок|бот))[ \t]+([A-Za-z0-9_-]{1,16})"
                         (str/trim line))]
    {:name name
     :role (if (= "бот" (str/lower-case role)) :bot :player)}))

(defn- serve-joined! [world reader writer name]
  (try
    (send-line! writer (str "Подключён " name))
    (loop []
      (when-let [line (.readLine reader)]
        (send-line! writer
                    (cond
                      (str/blank? line) "Ошибка FORMAT Пустая команда"
                      (join-command? line) "Ошибка ALREADY_JOINED Ты уже подключён"
                      :else (str "Получено: " line)))
        (recur)))
    (finally
      (state/unregister! world name))))

(defn- join-client! [world reader writer line]
  (if-let [{:keys [name role]} (parse-join line)]
    (case (state/register! world name role)
      :ok (serve-joined! world reader writer name)
      :name-taken (send-line! writer "Ошибка NAME_TAKEN Имя уже занято")
      :full (send-line! writer "Ошибка FULL Все места для игроков заняты")
      :bot-exists (send-line! writer "Ошибка BOT_EXISTS Бот уже подключён"))
    (send-line! writer
                (if (or (str/blank? line) (join-command? line))
                  "Ошибка FORMAT Ожидается: подключись как игрок или бот и имя"
                  "Ошибка NOT_JOINED Сначала подключись к игре"))))

(defn handle-client [world client]
  (let [address (.getRemoteSocketAddress client)]
    (println "Client connected:" address)
    (try
      (with-open [socket client
                  reader (io/reader socket :encoding "UTF-8")
                  writer (io/writer socket :encoding "UTF-8")]
        (when-let [line (.readLine reader)]
          (join-client! world reader writer line)))
      (catch IOException e
        (println "Connection error:" (.getMessage e)))
      (finally
        (println "Client disconnected:" address)))))

(defn start-server [port]
  (let [world (state/new-state)]
    (with-open [server (ServerSocket. port)]
      (println "Server listening on port" port)
      (while true
        (let [client (.accept server)]
          (future (handle-client world client)))))))

(ns maze-arena.protocol
  (:require [clojure.string :as str])
  (:import [java.io BufferedInputStream ByteArrayOutputStream]
           [java.nio ByteBuffer]
           [java.nio.charset CharacterCodingException StandardCharsets]))

(defn read-command [^BufferedInputStream input]
  (let [bytes (ByteArrayOutputStream. 513)]
    (loop []
      (let [byte (.read input)]
        (cond
          (= byte -1) (when (pos? (.size bytes)) :format)
          (= byte 10)
          (let [data (.toByteArray bytes)
                size (alength data)
                length (if (and (pos? size) (= 13 (aget data (dec size))))
                         (dec size)
                         size)]
            (if (> length 512)
              :format
              (try
                (str (.decode (.newDecoder StandardCharsets/UTF_8)
                              (ByteBuffer/wrap data 0 length)))
                (catch CharacterCodingException _ :format))))
          (= 513 (.size bytes)) :format
          :else (do (.write bytes byte) (recur)))))))

(def ^:private directions
  {"север" :north "юг" :south "запад" :west "восток" :east})

(def ^:private no-winners-marker "-")

(defn parse-command [line]
  (let [line (str/replace (str/trim line) #"[ \t]+" " ")
        words (str/split (str/lower-case line) #" ")]
    (cond
      (str/blank? line) {:type :format}
      (= "подключись" (first words))
      (let [[_ role name] (re-matches #"(?iu:подключись как (игрок|бот)) ([A-Za-z0-9_-]{1,16})" line)]
        (if (and name (not= no-winners-marker name))
          {:type :join :name name :role (if (= "бот" (str/lower-case role)) :bot :player)}
          {:type :format}))
      (and (= 3 (count words)) (= ["иди" "на"] (subvec words 0 2))
           (contains? directions (peek words)))
      {:type :move :direction (directions (peek words))}
      (= ["покажи" "карту"] words) {:type :snapshot}
      (= ["покажи" "результаты"] words) {:type :snapshot}
      (= ["покажи" "управление"] words) {:type :help}
      (= ["выйди" "из" "игры"] words) {:type :quit}
      :else {:type :unknown-command})))

(def ^:private errors
  {:format ["FORMAT" "Неверный формат команды"]
   :unknown-command ["UNKNOWN_COMMAND" "Неизвестная команда"]
   :not-joined ["NOT_JOINED" "Сначала подключись к игре"]
   :already-joined ["ALREADY_JOINED" "Ты уже подключён"]
   :name-taken ["NAME_TAKEN" "Имя уже занято"]
   :full ["FULL" "Все места для игроков заняты"]
   :bot-exists ["BOT_EXISTS" "Бот уже подключён"]
   :round-active ["ROUND_ACTIVE" "Раунд уже идёт"]
   :not-playing ["NOT_PLAYING" "Раунд ещё не идёт"]
   :cooldown ["COOLDOWN" "Следующий шаг пока недоступен"]
   :blocked ["BLOCKED" "Проход закрыт"]})

(defn error-line [error]
  (let [[code description] (errors error)]
    (str "Ошибка " code " " description)))

(def ^:private phases
  {:waiting "ожидание" :preparing "подготовка" :playing "игра" :results "итоги"})

(defn- round-line [{:keys [round phase deadline]}]
  (str "Раунд " round " " (phases phase) " " deadline))

(defn- player-line [{:keys [name role position move-at score] :or {move-at 0 score 0}}]
  (let [[x y] position]
    (str "Игрок " name " " (if (= :bot role) "бот" "игрок")
         " " x " " y " " score " нет 0 0 0 " move-at)))

(defn- treasure-line [[[x y] value]]
  (str "Сокровище " x " " y " " value))

(defn- winners-line [world]
  (str "Победители " (if (seq (:winners world)) (str/join " " (:winners world)) no-winners-marker)))

(defn snapshot [world now-ms]
  (into [(str "Состояние " (:revision world) " " now-ms)
         (round-line world)
         "Следующий предмет 0"]
        (concat (map-indexed #(str "Строка " %1 " " %2) (:maze world))
                (map player-line (vals (:players world)))
                (map treasure-line (:treasures world))
                [(winners-line world) "Конец состояния"])))

(defn update-block [before after now-ms]
  (let [old (:players before)
        new (:players after)
        changed (filter (fn [[key player]] (not= player (old key))) new)
        removed (remove (fn [[key _]] (contains? new key)) old)
        old-treasures (:treasures before)
        new-treasures (:treasures after)
        treasures-added (filter (fn [[cell value]] (not= value (get old-treasures cell)))
                                new-treasures)
        treasures-removed (remove #(contains? new-treasures %) (keys old-treasures))
        departed (map (fn [[_ {:keys [name]}]] (str "Удали игрока " name)) removed)
        events (concat
                 (mapcat (fn [[key {:keys [name position]}]]
                           (let [[x y] position]
                             (cond
                               (not (contains? old key))
                               [(str "Событие Игрок " name " подключился")]

                               (not= position (:position (old key)))
                               (cond-> [(str "Событие Игрок " name " переместился в " x " " y)]
                                 (and (contains? old-treasures position)
                                      (not (contains? new-treasures position)))
                                 (conj (str "Событие Игрок " name " подобрал сокровище "
                                            (old-treasures position)))))))
                         changed)
                 (for [[_ {:keys [name]}] removed]
                   (str "Событие Игрок " name " отключился"))
                 (when (and (= :playing (:phase before)) (= :waiting (:phase after)))
                   [(str "Событие Раунд " (:round before) " прерван")])
                 (when (and (= :playing (:phase before)) (= :results (:phase after)))
                   [(str "Событие Раунд " (:round after) " завершён")]))]
    (into [(str "Обновление " (:revision after) " " now-ms)]
          (concat (when (not= (round-line before) (round-line after)) [(round-line after)])
                  (map (comp player-line val) changed)
                  departed
                  (for [[x y] treasures-removed] (str "Удали сокровище " x " " y))
                  (map treasure-line treasures-added)
                  (when (not= (:winners before) (:winners after)) [(winners-line after)])
                  events
                  ["Конец обновления"]))))

(def help-block
  ["Справка"
   "Стрелки — движение. Enter — ввод и отправка команды. Esc — отмена или закрытие справки."
   "F1 — справка. F10 — выход."
   "Подключись: подключись как игрок ИМЯ или подключись как бот ИМЯ."
   "Движение: иди на север, иди на юг, иди на запад, иди на восток."
   "Запросы: покажи карту, покажи результаты, покажи управление, выйди из игры."
   "Для начала нужны хотя бы один игрок и бот. Подготовка длится 15 секунд."
   "Игроки могут стоять в одной клетке. Обычный интервал между шагами — 500 мс."
   "Сокровища подбираются при входе на клетку и приносят 1, 3 или 5 очков. Цель — набрать 30."
   "Правила следующих этапов: таймаут раунда через 5 минут, предметы применяются вручную."
   "Команды предметов: установи бомбу, перекрой проход, заморозь ИМЯ, активируй щит, ускорься."
   "Конец справки"])

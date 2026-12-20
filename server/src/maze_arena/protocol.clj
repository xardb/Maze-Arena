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

(def ^:private item-commands
  {"установи бомбу" :bomb "перекрой проход" :barricade
   "активируй щит" :shield "ускорься" :speed})

(def ^:private no-winners-marker "-")

(defn parse-command [line]
  (let [line (str/replace (str/trim line) #"[ \t]+" " ")
        normalized (str/lower-case line)
        words (str/split normalized #" ")]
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
      (contains? item-commands normalized)
      {:type :use-item :item (item-commands normalized)}
      (= "заморозь" (first words))
      (if-let [[_ target] (re-matches #"(?iu:заморозь) ([A-Za-z0-9_-]{1,16})" line)]
        {:type :use-item :item :freeze :target target}
        {:type :format})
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
   :full ["FULL" "Нет свободного места для этой роли"]
   :round-active ["ROUND_ACTIVE" "Раунд уже идёт"]
   :not-playing ["NOT_PLAYING" "Раунд ещё не идёт"]
   :cooldown ["COOLDOWN" "Следующий шаг пока недоступен"]
   :blocked ["BLOCKED" "Проход закрыт"]
   :frozen ["FROZEN" "Ты заморожен"]
   :no-item ["NO_ITEM" "У тебя нет нужного предмета"]
   :invalid-target ["INVALID_TARGET" "Нужен другой игрок"]
   :invalid-cell ["INVALID_CELL" "Клетка занята предметом или сокровищем"]
   :effect-active ["EFFECT_ACTIVE" "Эффект уже действует"]})

(defn error-line [error]
  (let [[code description] (errors error)]
    (str "Ошибка " code " " description)))

(def ^:private phases
  {:waiting "ожидание" :preparing "подготовка" :playing "игра" :results "итоги"})

(defn- round-line [{:keys [round phase deadline]}]
  (str "Раунд " round " " (phases phase) " " deadline))

(defn- next-item-line [world]
  (str "Следующий предмет " (get world :next-item-at 0)))

(def ^:private item-names
  {:bomb "бомба" :barricade "баррикада" :freeze "заморозка" :shield "щит" :speed "ускорение"})

(defn- player-line [{:keys [name role position score item frozen-until shield? speed-until move-at]
                     :or {score 0 frozen-until 0 speed-until 0 move-at 0}}]
  (let [[x y] position]
    (str "Игрок " name " " (if (= :bot role) "бот" "игрок")
         " " x " " y " " score " " (get item-names item "нет")
         " " frozen-until " " (if shield? 1 0) " " speed-until " " move-at)))

(defn- treasure-line [[[x y] value]]
  (str "Сокровище " x " " y " " value))

(defn- item-line [[[x y] item]]
  (str "Предмет " x " " y " " (item-names item)))

(defn- bomb-line [[[x y] {:keys [owner arm expires]}]]
  (str "Бомба " x " " y " " owner " " arm " " expires))

(defn- barricade-line [[[x y] {:keys [owner expires]}]]
  (str "Баррикада " x " " y " " owner " " expires))

(def ^:private board-objects
  [[:treasures "сокровище" treasure-line]
   [:items "предмет" item-line]
   [:bombs "бомбу" bomb-line]
   [:barricades "баррикаду" barricade-line]])

(defn- winners-line [world]
  (str "Победители " (if (seq (:winners world)) (str/join " " (:winners world)) no-winners-marker)))

(defn snapshot [world now-ms]
  (into [(str "Состояние " (:revision world) " " now-ms)
         (round-line world)
         (next-item-line world)]
        (concat (map-indexed #(str "Строка " %1 " " %2) (:maze world))
                (map player-line (vals (:players world)))
                (mapcat (fn [[key _ render]] (map render (get world key))) board-objects)
                [(winners-line world) "Конец состояния"])))

(defn- object-changes [before after [key label render]]
  (let [old (get before key)
        new (get after key)]
    (concat (for [[x y :as cell] (keys old) :when (not (contains? new cell))]
              (str "Удали " label " " x " " y))
            (for [[cell value :as entry] new :when (not= value (get old cell))]
              (render entry)))))

(defn- placement-event [name item [x y]]
  (str "Событие Игрок " name " установил " item " в " x " " y))

(defn- item-event [[event name detail]]
  (case event
    :picked-item (str "Событие Игрок " name " подобрал предмет " (item-names detail))
    :placed-bomb (placement-event name "бомбу" detail)
    :placed-barricade (placement-event name "баррикаду" detail)
    :froze-player (str "Событие Игрок " name " заморозил игрока " detail)
    :activated-shield (str "Событие Игрок " name " активировал щит")
    :sped-up (str "Событие Игрок " name " ускорился")
    :lost-points (str "Событие Игрок " name " потерял " detail " очков")
    :shield-blocked (str "Событие Щит игрока " name " сработал")))

(defn- player-events [old changed removed old-treasures new-treasures]
  (concat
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
     (str "Событие Игрок " name " отключился"))))

(defn- round-events [before after]
  (when (= :playing (:phase before))
    (case (:phase after)
      :waiting [(str "Событие Раунд " (:round before) " прерван")]
      :results [(str "Событие Раунд " (:round after) " завершён")]
      nil)))

(defn update-block
  ([before after now-ms] (update-block before after now-ms []))
  ([before after now-ms action-events]
   (let [old (:players before)
         new (:players after)
         changed (filter (fn [[key player]] (not= player (old key))) new)
         removed (remove (fn [[key _]] (contains? new key)) old)
         departed (map (fn [[_ {:keys [name]}]] (str "Удали игрока " name)) removed)]
     (into [(str "Обновление " (:revision after) " " now-ms)]
           (concat (when (not= (round-line before) (round-line after)) [(round-line after)])
                   (when (not= (next-item-line before) (next-item-line after)) [(next-item-line after)])
                   (map (comp player-line val) changed)
                   departed
                   (mapcat #(object-changes before after %) board-objects)
                   (when (not= (:winners before) (:winners after)) [(winners-line after)])
                   (player-events old changed removed (:treasures before) (:treasures after))
                   (for [[[x y :as cell] item] (:items after) :when (not (contains? (:items before) cell))]
                     (str "Событие Появился предмет " (item-names item) " в " x " " y))
                   (map item-event action-events)
                   (round-events before after)
                   ["Конец обновления"])))))

(def help-block
  ["Справка"
   "Стрелки — движение. Enter — ввод и отправка команды. Esc — отмена или закрытие справки."
   "F1 — справка. F10 — выход."
   "Пробел — использовать предмет из инвентаря. Для заморозки введи имя цели и нажми Enter."
   "Подключись: подключись как игрок ИМЯ или подключись как бот ИМЯ."
   "Движение: иди на север, иди на юг, иди на запад, иди на восток."
   "Запросы: покажи карту, покажи результаты, покажи управление, выйди из игры."
   "До четырёх участников. Нужен хотя бы один человек и один бот. Подготовка длится 15 секунд."
   "Игроки могут стоять в одной клетке. Обычный интервал между шагами — 400 мс."
   "Сокровища подбираются при входе на клетку и приносят 1, 3 или 5 очков. Цель — набрать 60."
   "Если никто не набрал 60 очков за 5 минут, побеждают лидеры по счёту. Итоги видны 15 секунд."
   "Предметы появляются каждые 10 секунд, если на карте их меньше трёх."
   "Чтобы подобрать предмет, войди на клетку с пустым инвентарём. В инвентаре одно место."
   "Команды предметов: установи бомбу, перекрой проход, заморозь ИМЯ, активируй щит, ускорься."
   "Бомба взводится через 2 секунды и исчезает через 30. Вошедший противник теряет до 5 очков."
   "Владелец ловушку не активирует. При срабатывании она исчезает."
   "Баррикада закрывает клетку на 10 секунд, заморозка длится 3 секунды."
   "Щит поглощает одну бомбу или заморозку. Ускорение сокращает интервал шага до 200 мс на 5 секунд."
   "Конец справки"])

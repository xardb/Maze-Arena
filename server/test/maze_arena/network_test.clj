(ns maze-arena.network-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [maze-arena.network :as network]
            [maze-arena.state :as state])
  (:import [java.net InetAddress ServerSocket Socket]))

(defn- send! [writer line]
  (.write writer (str line "\n"))
  (.flush writer))

(defn- next-line [reader]
  (loop []
    (let [line (.readLine reader)]
      (if (and line (str/starts-with? line "Время "))
        (recur)
        line))))

(defn- block [reader end]
  (loop [line (next-line reader), lines []]
    (if line
      (if (= line end)
        lines
        (recur (.readLine reader) (conj lines line)))
      (throw (ex-info "Connection closed before end of block" {:lines lines})))))

(deftest clients-receive-complete-blocks-in-revision-order
  (if-let [serve! (ns-resolve 'maze-arena.network 'serve!)]
    (with-open [server (ServerSocket. 0 50 (InetAddress/getByName "127.0.0.1"))]
      (let [clock (atom 10)
            serving (future (serve! server (fn [] @clock)))
            port (.getLocalPort server)]
        (try
          (with-open [alice (Socket. "127.0.0.1" port)
                      a-in (io/reader alice :encoding "UTF-8")
                      a-out (io/writer alice :encoding "UTF-8")
                      bot (Socket. "127.0.0.1" port)
                      b-in (io/reader bot :encoding "UTF-8")
                      b-out (io/writer bot :encoding "UTF-8")]
            (.setSoTimeout alice 3000)
            (.setSoTimeout bot 3000)
            (send! a-out "ПОДКЛЮЧИСЬ  КАК\tИГРОК Alice")
            (is (= "Подключён Alice" (next-line a-in)))
            (let [snapshot (block a-in "Конец состояния")]
              (is (= ["Состояние 1 10" "Раунд 0 ожидание 0" "Следующий предмет 0"]
                     (take 3 snapshot)))
              (is (= 15 (count (filter #(str/starts-with? % "Строка ") snapshot)))))
            (send! b-out "подключись как бот Bot")
            (is (= "Подключён Bot" (next-line b-in)))
            (is (= "Состояние 2 10" (first (block b-in "Конец состояния"))))
            (is (= "Обновление 2 10" (first (block a-in "Конец обновления"))))
            (send! a-out "иди на север")
            (is (str/starts-with? (next-line a-in) "Ошибка NOT_PLAYING "))
            (reset! clock 15010)
            (let [snapshot (block a-in "Конец состояния")
                  [x y] (->> snapshot
                             (some #(re-matches #"Игрок Alice игрок (\d+) (\d+) .*" %))
                             rest
                             (mapv parse-long))
                  board (vec (for [line snapshot
                                   :let [row (re-matches #"Строка \d+ ([.#]+)" line)]
                                   :when row] (second row)))
                  treasures (into {} (for [line snapshot
                                           :let [record (re-matches #"Сокровище (\d+) (\d+) (\d+)" line)]
                                           :when record
                                           :let [[tx ty value] (map parse-long (rest record))]]
                                       [[tx ty] value]))
                  [command tx ty] (some (fn [[_ tx ty :as step]]
                                          (when (= \. (get (get board ty) tx)) step))
                                        [["иди на север" x (dec y)]
                                         ["иди на юг" x (inc y)]
                                         ["иди на запад" (dec x) y]
                                         ["иди на восток" (inc x) y]])]
              (is (= "Состояние 3 15010" (first snapshot)))
              (is (= 5 (count treasures)))
              (is (= "Состояние 3 15010" (first (block b-in "Конец состояния"))))
              (is (= "Время 15010" (.readLine b-in)))
              (with-open [late (Socket. "127.0.0.1" port)
                          in (io/reader late :encoding "UTF-8")
                          out (io/writer late :encoding "UTF-8")]
                (.setSoTimeout late 3000)
                (send! out "подключись как игрок Late")
                (is (str/starts-with? (next-line in) "Ошибка ROUND_ACTIVE "))
                (is (nil? (.readLine in))))
              (send! a-out command)
              (let [update (block a-in "Конец обновления")
                    score (get treasures [tx ty] 0)]
                (is (= "Обновление 4 15010" (first update)))
                (is (some #{(str "Игрок Alice игрок " tx " " ty " " score " нет 0 0 0 15510")} update))
                (is (some #{(str "Событие Игрок Alice переместился в " tx " " ty)} update))
                (when (pos? score)
                  (is (some #{(str "Удали сокровище " tx " " ty)} update))
                  (is (some #(str/starts-with? % "Сокровище ") update)))
                (is (= update (block b-in "Конец обновления"))))
              (is (= "Команда выполнена 4" (next-line a-in)))
              (send! a-out command)
              (is (str/starts-with? (next-line a-in) "Ошибка COOLDOWN "))
              (send! a-out "покажи карту")
              (is (= "Состояние 4 15010" (first (block a-in "Конец состояния"))))
              (send! a-out "покажи результаты")
              (is (= "Состояние 4 15010" (first (block a-in "Конец состояния"))))
              (send! a-out "покажи управление")
              (is (= "Справка" (first (block a-in "Конец справки"))))
              (reset! clock 315010)
              (send! a-out command)
              (let [result (block a-in "Конец обновления")]
                (is (= "Обновление 5 315010" (first result)))
                (is (some #{"Раунд 1 итоги 330010"} result))
                (is (= result (block b-in "Конец обновления"))))
              (is (str/starts-with? (next-line a-in) "Ошибка NOT_PLAYING "))
              (reset! clock 330010)
              (let [snapshot (block a-in "Конец состояния")]
                (is (= ["Состояние 6 330010" "Раунд 2 игра 630010"] (take 2 snapshot)))
                (is (some #{"Событие Раунд 2 начался"} snapshot))
                (is (= snapshot (block b-in "Конец состояния")))))
            (send! b-out "выйди из игры")
            (is (= "До свидания" (next-line b-in)))
            (is (some #{"Удали игрока Bot"} (block a-in "Конец обновления"))))
          (finally
            (.close server)
            (deref serving 3000 nil)))))
    (is false "TCP server must expose its accept loop for a bound socket")))

(deftest item-action-publishes-the-state-before-acknowledging
  (let [world (state/new-state)
        clock (atom 10)]
    (with-redefs [state/new-state (constantly world)]
      (with-open [server (ServerSocket. 0 50 (InetAddress/getByName "127.0.0.1"))]
        (let [serving (future (network/serve! server #(deref clock)))
              port (.getLocalPort server)]
          (try
            (with-open [alice (Socket. "127.0.0.1" port)
                        a-in (io/reader alice :encoding "UTF-8")
                        a-out (io/writer alice :encoding "UTF-8")
                        bot (Socket. "127.0.0.1" port)
                        b-in (io/reader bot :encoding "UTF-8")
                        b-out (io/writer bot :encoding "UTF-8")]
              (.setSoTimeout alice 3000)
              (.setSoTimeout bot 3000)
              (send! a-out "подключись как игрок Alice")
              (is (= "Подключён Alice" (next-line a-in)))
              (block a-in "Конец состояния")
              (send! b-out "подключись как бот Bot")
              (is (= "Подключён Bot" (next-line b-in)))
              (block b-in "Конец состояния")
              (block a-in "Конец обновления")
              (reset! clock 15010)
              (is (some #{"Следующий предмет 45010"} (block a-in "Конец состояния")))
              (block b-in "Конец состояния")
              (send! a-out "активируй щит")
              (is (str/starts-with? (next-line a-in) "Ошибка NO_ITEM "))
              (dosync (alter world assoc-in [:players "alice" :item] :shield))
              (send! a-out "активируй щит")
              (let [update (block a-in "Конец обновления")]
                (is (= "Обновление 4 15010" (first update)))
                (is (some #(re-matches #"Игрок Alice игрок \d+ \d+ 0 нет 0 1 0 0" %) update))
                (is (some #{"Событие Игрок Alice активировал щит"} update))
                (is (= update (block b-in "Конец обновления"))))
              (is (= "Команда выполнена 4" (next-line a-in)))
              (reset! clock 45010)
              (let [update (block a-in "Конец обновления")
                    [_ x y item] (some #(re-matches #"Предмет (\d+) (\d+) (\S+)" %) update)]
                (is (= "Обновление 5 45010" (first update)))
                (is (some #{"Следующий предмет 75010"} update))
                (is (some #{(str "Событие Появился предмет " item " в " x " " y)} update))
                (is (= update (block b-in "Конец обновления")))))
            (finally
              (.close server)
              (deref serving 3000 nil))))))))

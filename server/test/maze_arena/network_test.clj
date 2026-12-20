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

(defn- game-flow-shuffle [cells]
  ;; Place Alice and Bot first, then five treasures to Alice's east.
  (let [preferred (zipmap [[5 3] [13 13] [6 3] [7 3] [8 3] [9 3] [10 3]]
                          (range))]
    (vec (sort-by (juxt #(get preferred % (count preferred)) identity) cells))))

(deftest server-prints-game-events-without-movement
  (let [sessions (atom {})
        waiting @(state/new-state)
        joined (assoc waiting :revision 1
                      :players {"alice" {:name "Alice" :role :player :position [5 3]}})
        playing (assoc joined :revision 2 :round 1 :phase :playing :treasures {[6 3] 5})
        moved (-> playing
                  (assoc :revision 3 :treasures {} :items {[7 9] :shield})
                  (assoc-in [:players "alice" :position] [6 3]))
        finished (assoc moved :revision 4 :phase :results :winners ["Alice"])
        log (with-out-str
              (#'network/publish! sessions {:before waiting :after joined} 10)
              (#'network/publish! sessions {:before joined :after playing} 15120)
              (#'network/publish! sessions {:before playing :after moved} 25120)
              (#'network/publish! sessions {:before moved :after finished} 30000)
              (#'network/publish! sessions {:before finished :after finished} 30050))]
    (is (= ["[10 мс] Событие Игрок Alice подключился"
            "[15120 мс] Событие Раунд 1 начался"
            "[25120 мс] Событие Игрок Alice подобрал сокровище 5"
            "[25120 мс] Событие Появился предмет щит в 7 9"
            "[30000 мс] Событие Раунд 1 завершён"]
           (str/split-lines log)))))

(deftest clients-receive-complete-blocks-in-revision-order
  (with-redefs [clojure.core/shuffle game-flow-shuffle
                clojure.core/rand-nth last]
    (with-open [server (ServerSocket. 0 50 (InetAddress/getByName "127.0.0.1"))]
      (let [clock (atom 10)
            serving (future (network/serve! server (fn [] @clock)))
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
                  command "иди на восток"]
              (is (= "Состояние 3 15010" (first snapshot)))
              (is (some #{"Игрок Alice игрок 5 3 0 нет 0 0 0 0"} snapshot))
              (is (some #{"Сокровище 6 3 5"} snapshot))
              (is (= 5 (count (filter #(str/starts-with? % "Сокровище ") snapshot))))
              (is (= snapshot (block b-in "Конец состояния")))
              (is (= "Время 15010" (.readLine b-in)))
              (with-open [late (Socket. "127.0.0.1" port)
                          in (io/reader late :encoding "UTF-8")
                          out (io/writer late :encoding "UTF-8")]
                (.setSoTimeout late 3000)
                (send! out "подключись как игрок Late")
                (is (str/starts-with? (next-line in) "Ошибка ROUND_ACTIVE "))
                (is (nil? (.readLine in))))
              (send! a-out command)
              (let [update (block a-in "Конец обновления")]
                (is (= "Обновление 4 15010" (first update)))
                (is (some #{"Игрок Alice игрок 6 3 5 нет 0 0 0 15410"} update))
                (is (some #{"Удали сокровище 6 3"} update))
                (is (= ["Сокровище 5 3 5"] (filter #(str/starts-with? % "Сокровище ") update)))
                (is (some #{"Событие Игрок Alice переместился в 6 3"} update))
                (is (some #{"Событие Игрок Alice подобрал сокровище 5"} update))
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
              ;; Walk back through the respawned treasures, then turn east again.
              (doseq [step (range 1 11)]
                (let [revision (+ 4 step)
                      time (+ 15010 (* 400 step))]
                  (reset! clock time)
                  (send! a-out (if (<= 5 step 9) "иди на запад" command))
                  (let [update (block a-in "Конец обновления")]
                    (is (= (str "Обновление " revision " " time) (first update)))
                    (is (= update (block b-in "Конец обновления"))))
                  (is (= (str "Команда выполнена " revision) (next-line a-in)))))
              (reset! clock 19410)
              (send! a-out command)
              (let [result (block a-in "Конец обновления")]
                (is (= "Обновление 15 19410" (first result)))
                (is (some #{"Игрок Alice игрок 7 3 60 нет 0 0 0 19810"} result))
                (is (some #{"Удали сокровище 7 3"} result))
                (is (some #{"Событие Игрок Alice подобрал сокровище 5"} result))
                (is (some #{"Раунд 1 итоги 34410"} result))
                (is (some #{"Победители Alice"} result))
                (is (some #{"Событие Раунд 1 завершён"} result))
                (is (= result (block b-in "Конец обновления"))))
              (is (= "Команда выполнена 15" (next-line a-in)))
              (send! a-out command)
              (is (str/starts-with? (next-line a-in) "Ошибка NOT_PLAYING "))
              (reset! clock 34410)
              (let [snapshot (block a-in "Конец состояния")]
                (is (= ["Состояние 16 34410" "Раунд 2 игра 334410"] (take 2 snapshot)))
                (is (some #{"Событие Раунд 2 начался"} snapshot))
                (is (some #{"Игрок Alice игрок 5 3 0 нет 0 0 0 0"} snapshot))
                (is (= snapshot (block b-in "Конец состояния"))))
              (reset! clock 334410)
              (send! a-out command)
              (let [result (block a-in "Конец обновления")]
                (is (= "Обновление 17 334410" (first result)))
                (is (some #{"Раунд 2 итоги 349410"} result))
                (is (= result (block b-in "Конец обновления"))))
              (is (str/starts-with? (next-line a-in) "Ошибка NOT_PLAYING "))
              (reset! clock 349410)
              (let [snapshot (block a-in "Конец состояния")]
                (is (= ["Состояние 18 349410" "Раунд 3 игра 649410"] (take 2 snapshot)))
                (is (some #{"Событие Раунд 3 начался"} snapshot))
                (is (= snapshot (block b-in "Конец состояния")))))
            (send! b-out "выйди из игры")
            (is (= "До свидания" (next-line b-in)))
            (is (some #{"Удали игрока Bot"} (block a-in "Конец обновления"))))
          (finally
            (.close server)
            (deref serving 3000 nil)))))))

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
              (is (some #{"Следующий предмет 25010"} (block a-in "Конец состояния")))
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
              (reset! clock 25010)
              (let [update (block a-in "Конец обновления")
                    [_ x y item] (some #(re-matches #"Предмет (\d+) (\d+) (\S+)" %) update)]
                (is (= "Обновление 5 25010" (first update)))
                (is (some #{"Следующий предмет 35010"} update))
                (is (some #{(str "Событие Появился предмет " item " в " x " " y)} update))
                (is (= update (block b-in "Конец обновления")))))
            (finally
              (.close server)
              (deref serving 3000 nil))))))))

(ns maze-arena.protocol-test
  (:require [clojure.test :refer [deftest is]]
            [maze-arena.protocol :as protocol])
  (:import [java.io BufferedInputStream ByteArrayInputStream]
           [java.nio.charset StandardCharsets]))

(defn- input [bytes]
  (BufferedInputStream. (ByteArrayInputStream. bytes)))

(deftest command-framing-counts-utf8-bytes-and-allows-crlf
  (let [command (apply str (repeat 256 "я"))
        bytes (.getBytes (str command "\r\n" command "x\n") StandardCharsets/UTF_8)
        stream (input bytes)]
    (is (= command (protocol/read-command stream)))
    (is (= :format (protocol/read-command stream)))))

(deftest command-framing-rejects-truncated-or-invalid-utf8
  (is (= :format (protocol/read-command (input (byte-array [-61 10])))))
  (is (= :format (protocol/read-command (input (byte-array [65])))))
  (is (nil? (protocol/read-command (input (byte-array 0))))))

(deftest standalone-dash-is-reserved-for-no-winner
  (is (= {:type :format} (protocol/parse-command "подключись как игрок -")))
  (is (= {:type :format} (protocol/parse-command "подключись как бот -")))
  (is (= {:type :join :name "A-B" :role :player}
         (protocol/parse-command "подключись как игрок A-B")))
  (is (= {:type :join :name "-Bot" :role :bot}
         (protocol/parse-command "подключись как бот -Bot"))))

(deftest item-idioms-use-the-normal-command-parser
  (doseq [[command item] {"установи бомбу" :bomb "перекрой проход" :barricade
                          "активируй щит" :shield "ускорься" :speed}]
    (is (= {:type :use-item :item item} (protocol/parse-command command))))
  (is (= {:type :use-item :item :freeze :target "Bot"}
         (protocol/parse-command "ЗАМОРОЗЬ\t Bot")))
  (is (= {:type :format} (protocol/parse-command "заморозь"))))

(deftest item-records-and-removals-use-the-protocol-format
  (let [before {:revision 3 :round 1 :phase :playing :deadline 315000 :next-item-at 45000
                :maze ["....."]
                :players {"alice" {:name "Alice" :role :player :position [0 0] :score 3
                                   :item :barricade :frozen-until 3000 :shield? true :speed-until 7000}}
                :items {[1 0] :freeze}
                :bombs {[2 0] {:owner "Bot" :arm 2100 :expires 30100}}
                :barricades {[3 0] {:owner "Alice" :expires 11000}}}
        after (-> before
                  (assoc :revision 4 :next-item-at 75000 :items {} :bombs {} :barricades {})
                  (update-in [:players "alice"] dissoc :shield?))
        snapshot (protocol/snapshot before 1000)]
    (is (= ["Следующий предмет 45000" "Строка 0 ....."
            "Игрок Alice игрок 0 0 3 баррикада 3000 1 7000 0"
            "Предмет 1 0 заморозка" "Бомба 2 0 Bot 2100 30100"
            "Баррикада 3 0 Alice 11000"]
           (subvec snapshot 2 8)))
    (is (= ["Обновление 4 2000" "Следующий предмет 75000"
            "Игрок Alice игрок 0 0 3 баррикада 3000 0 7000 0"
            "Удали предмет 1 0" "Удали бомбу 2 0" "Удали баррикаду 3 0"
            "Конец обновления"]
           (protocol/update-block before after 2000)))))

(deftest winning-pickup-is-one-update
  (let [alice {:name "Alice" :role :player :position [3 3] :score 27}
        before {:revision 8 :round 1 :phase :playing :deadline 300000
                :players {"alice" alice} :treasures {[4 3] 5} :winners []}
        after (assoc before :revision 9 :phase :results :deadline 15100
                     :players {"alice" (assoc alice :position [4 3] :score 32 :move-at 600)}
                     :treasures {[6 3] 1} :winners ["Alice"])]
    (is (= ["Обновление 9 100"
            "Раунд 1 итоги 15100"
            "Игрок Alice игрок 4 3 32 нет 0 0 0 600"
            "Удали сокровище 4 3"
            "Сокровище 6 3 1"
            "Победители Alice"
            "Событие Игрок Alice переместился в 4 3"
            "Событие Игрок Alice подобрал сокровище 5"
            "Событие Раунд 1 завершён"
            "Конец обновления"]
           (protocol/update-block before after 100)))))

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

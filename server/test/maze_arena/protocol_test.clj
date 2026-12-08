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

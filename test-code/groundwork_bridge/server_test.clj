(ns groundwork-bridge.server-test
  "Jetty by the settings: the PROXY protocol, the Server header, the
   request's size, the ws message's size, virtual threads."
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [groundwork-bridge.api :as bridge]
   [groundwork-bridge.test-log :refer [log]]
   [groundwork-bridge.test-meter :refer [with-new-meter]]
   [groundwork-bridge.test-shaper :refer [shaper]])
  (:import
   (java.net Socket StandardProtocolFamily URI UnixDomainSocketAddress)
   (java.net.http HttpClient WebSocket$Listener)
   (java.nio.channels Channels ServerSocketChannel SocketChannel)
   (java.nio.file Files Path)))

(def ^:private settings
  {:ip "127.0.0.1" :port 0 :proxy-protocol :disable
   :client-address-header nil :server-header nil
   :max-body-bytes 8388608 :max-request-head-bytes 8192 :max-ws-message-bytes 64
   :idle-timeout-ms 120000 :threads {:min 8 :max 50 :idle-timeout-ms 60000}
   :addresses {:http "/mail/http" :sse "/mail/sse" :ws "/mail/ws"}
   :ping-every-ms 25000 :sse-reconnect-after-ms 3000 :ws-reopen-after-ms 1000
   :stop-wait-ms 10000 :stop-wait-after-cut-ms 1000
   :rate-limit-buckets-before-cleanup 10000
   :metric-buckets {:answer-seconds [0.05 1]}})

(defn- say-where-and-how [request]
  {:status  200
   :headers {"content-type" "text/plain"}
   :body    (str (:remote-addr request) " " (.isVirtual (Thread/currentThread)))})

(defn- with-server [ring-handler settings f]
  (let [server (bridge/start-server! ring-handler settings {:log log})]
    (try (f (:port server)) (finally (bridge/stop-server! server)))))

(defn- ask
  "Writes text on a new socket; the answer's status line, its headers, and
   its last line. Nil when the server closed the socket without one."
  [port text]
  (with-open [socket (Socket. "127.0.0.1" (int port))]
    (.setSoTimeout socket 5000)
    (.write (.getOutputStream socket) (.getBytes ^String text))
    (let [reader ^java.io.BufferedReader (io/reader (.getInputStream socket))
          lines  (vec (take-while some? (repeatedly #(try (.readLine reader) (catch java.io.IOException _ nil)))))]
      (when (seq lines)
        {:status (first lines) :lines lines :last (peek lines)}))))

(defn- get-text [port & headers]
  (str "GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n" (str/join (map #(str % "\r\n") headers)) "\r\n"))

(def ^:private proxy-line "PROXY TCP4 203.0.113.7 127.0.0.1 51000 80\r\n")

(deftest every-request-runs-on-a-virtual-thread
  (with-server say-where-and-how settings
    (fn [port]
      (is (= "127.0.0.1 true" (:last (ask port (get-text port))))))))

(deftest the-proxy-protocol-by-the-setting
  (testing ":disable: a PROXY line is no HTTP"
    (with-server say-where-and-how settings
      (fn [port]
        (is (str/includes? (:status (ask port (str proxy-line (get-text port)))) "400")))))
  (testing ":optional: both, the asker's address from the PROXY line"
    (with-server say-where-and-how (assoc settings :proxy-protocol :optional)
      (fn [port]
        (is (= "203.0.113.7 true" (:last (ask port (str proxy-line (get-text port))))))
        (is (= "127.0.0.1 true" (:last (ask port (get-text port))))))))
  (testing ":enable: only with the PROXY line; without it the socket is closed"
    (with-server say-where-and-how (assoc settings :proxy-protocol :enable)
      (fn [port]
        (is (= "203.0.113.7 true" (:last (ask port (str proxy-line (get-text port))))))
        (is (nil? (ask port (get-text port))))))))

(deftest the-server-header-is-the-setting-s
  (testing "nil: none, and not Jetty's"
    (with-server say-where-and-how settings
      (fn [port]
        (is (not-any? #(str/starts-with? (str/lower-case %) "server:") (:lines (ask port (get-text port))))))))
  (testing "a text: that"
    (with-server say-where-and-how (assoc settings :server-header "shop")
      (fn [port]
        (is (some #{"Server: shop"} (:lines (ask port (get-text port)))))))))

(deftest a-request-head-over-the-setting-is-refused
  (with-server say-where-and-how (assoc settings :max-request-head-bytes 1024)
    (fn [port]
      (is (str/includes? (:status (ask port (get-text port (str "x-long: " (apply str (repeat 2000 "a")))))) "431"))
      (is (str/includes? (:status (ask port (str "GET /" (apply str (repeat 2000 "a")) " HTTP/1.1\r\nHost: localhost\r\n\r\n"))) "414"))
      (is (str/includes? (:status (ask port (get-text port "x-short: a"))) "200") "within it, answered"))))

(defn- count-body
  "Answers how many bytes the request's body held; the path /large takes
   up to 64, every other the settings' limit."
  [request]
  (let [request (if (= "/large" (:uri request)) (bridge/limit-request-body request 64) request)]
    {:status 200 :headers {"content-type" "text/plain"} :body (str (count (slurp (:body request))))}))

(defn- post-text [path body]
  (str "POST " path " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nContent-Length: " (count body) "\r\n\r\n" body))

(defn- post-chunked [path body]
  (str "POST " path " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nTransfer-Encoding: chunked\r\n\r\n"
       (Integer/toHexString (count body)) "\r\n" body "\r\n0\r\n\r\n"))

(deftest a-body-is-read-up-to-the-setting-or-to-what-its-route-takes
  (with-server count-body (assoc settings :max-body-bytes 16)
    (fn [port]
      (let [of (fn [byte-count] (apply str (repeat byte-count "a")))]
        (testing "the settings' limit, for a route that says nothing"
          (is (= "16" (:last (ask port (post-text "/" (of 16))))))
          (is (str/includes? (:status (ask port (post-text "/" (of 17)))) "413"))
          (is (str/includes? (:status (ask port (post-chunked "/" (of 17)))) "413") "with no Content-Length, at the byte past it"))
        (testing "a route that takes more reads more, up to its own"
          (is (= "64" (:last (ask port (post-text "/large" (of 64))))))
          (is (= "64" (:last (ask port (post-chunked "/large" (of 64))))))
          (is (str/includes? (:status (ask port (post-text "/large" (of 65)))) "413"))
          (is (str/includes? (:status (ask port (post-chunked "/large" (of 65)))) "413")))
        (testing "a request without a body is as it was"
          (is (= "0" (:last (ask port "POST / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nContent-Length: 0\r\n\r\n")))))))))

(deftest a-ws-message-over-the-setting-closes-the-line
  (let [opened  (promise)
        closed  (promise)
        options (with-new-meter {:shaper shaper :log log :find-rate-limit-key (constantly "one asker")
                                 :on-sse-open nil :on-sse-close nil
                                 :on-ws-open #(deliver opened %) :on-ws-close #(deliver closed %)})
        routes  (bridge/make-routes-for-messages {} settings options)]
    (with-server (bridge/make-ring-handler-from-routes routes {:files nil :not-found nil}) settings
      (fn [port]
        (let [code   (promise)
              socket (.join (.buildAsync (.newWebSocketBuilder (HttpClient/newHttpClient))
                                         (URI. (str "ws://localhost:" port "/mail/ws"))
                                         (reify WebSocket$Listener
                                           (onClose [_ _socket status _reason]
                                             (deliver code status)
                                             nil))))]
          (is (some? (deref opened 5000 nil)))
          (.join (.sendText socket (str "{\"x/y\":\"" (apply str (repeat 100 "a")) "\"}") true))
          (is (= 1009 (deref code 5000 nil)) "too big")
          (is (some? (deref closed 5000 nil)) "on-ws-close ran"))))))

(defn- socket-path
  "A short path for a unix socket (their names have a small limit)."
  []
  (str (Files/createTempDirectory "bridge" (make-array java.nio.file.attribute.FileAttribute 0)) "/s"))

(defn- ask-at-path
  "Writes text on a new connection to the unix socket; the answer's status
   line and its last line."
  [path text]
  (with-open [channel (SocketChannel/open StandardProtocolFamily/UNIX)]
    (.connect channel (UnixDomainSocketAddress/of ^String path))
    (.write channel (java.nio.ByteBuffer/wrap (.getBytes ^String text)))
    (let [lines (vec (line-seq (io/reader (Channels/newInputStream channel))))]
      {:status (first lines) :last (peek lines)})))

(deftest a-server-at-a-unix-socket
  (let [path     (socket-path)
        at-path  (-> settings (dissoc :ip :port) (assoc :unix-socket path))
        there?   #(Files/exists (Path/of ^String path (make-array String 0)) (make-array java.nio.file.LinkOption 0))
        say-thread (fn [_request] {:status 200 :headers {"content-type" "text/plain"} :body (str (.isVirtual (Thread/currentThread)))})]
    (testing "a socket an earlier run left at the path is replaced"
      (.close (doto (ServerSocketChannel/open StandardProtocolFamily/UNIX) (.bind (UnixDomainSocketAddress/of ^String path))))
      (is (there?)))
    (let [server (bridge/start-server! say-thread at-path {:log log})]
      (try
        (testing "the started server says its path, and no port"
          (is (= path (:unix-socket server)))
          (is (not (contains? server :port))))
        (testing "a request on the socket is answered, on a virtual thread"
          (let [answer (ask-at-path path (get-text nil))]
            (is (str/includes? (:status answer) "200"))
            (is (= "true" (:last answer)))))
        (finally (bridge/stop-server! server))))
    (is (not (there?)) "the stopped server removed its socket")
    (testing "a file at the path is somebody's: it stays, and the server does not start"
      (spit path "not a socket")
      (is (= :groundwork-bridge/unix-socket-path-taken
             (try (bridge/start-server! say-thread at-path {:log log}) nil
                  (catch clojure.lang.ExceptionInfo e (:type (ex-data e))))))
      (is (= "not a socket" (slurp path))))))

(defn- bridge-threads
  "Jetty's own threads alive now (the pool's name is bridge)."
  []
  (count (filter #(str/starts-with? (.getName ^Thread %) "bridge") (keys (Thread/getAllStackTraces)))))

(deftest a-server-that-cannot-start-leaves-nothing-running
  (with-server say-where-and-how settings
    (fn [port]
      (let [before (bridge-threads)]
        (is (thrown? Exception (bridge/start-server! say-where-and-how (assoc settings :port port) {:log log}))
            "its port is taken")
        (is (= before (bridge-threads)) "the threads it had begun are gone")))))


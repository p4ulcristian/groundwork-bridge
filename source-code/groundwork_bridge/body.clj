(ns groundwork-bridge.body
  "A request's body, read up to a limit. The server gives every request a
   body that takes the settings' :max-body-bytes and no more; a handler that
   takes more for its own route says how much (limit-request-body). Reading
   past the limit, or at all when the request's Content-Length is already
   over it, throws Jetty's own 413, which Jetty answers.

   The body as it arrived stays in the request beside the limited one, at
   :groundwork-bridge/body: {:stream :read :length}, the stream, how many
   bytes of it were read so far (counted across limits), and the request's
   Content-Length, nil when it has none."
  (:import
   (java.io InputStream)
   (java.util.concurrent.atomic AtomicLong)
   (org.eclipse.jetty.http HttpException$RuntimeException)))

(defn- make-too-large [limit]
  (HttpException$RuntimeException. 413 (str "The request's body is over " limit " bytes.")))

(defn- make-limited-stream
  "The stream, read through: a byte past the limit throws."
  ^InputStream [{:keys [^InputStream stream ^AtomicLong read length]} limit]
  (let [refuse-by-length! (fn [] (when (and length (> (long length) (long limit)))
                                   (throw (make-too-large limit))))
        count!            (fn [byte-count]
                            (when (and (pos? byte-count) (> (.addAndGet read byte-count) (long limit)))
                              (throw (make-too-large limit)))
                            byte-count)]
    (proxy [InputStream] []
      (read
        ([]
         (refuse-by-length!)
         (let [one-byte (.read stream)]
           (when-not (neg? one-byte) (count! 1))
           one-byte))
        ([buffer]
         (refuse-by-length!)
         (count! (.read stream ^bytes buffer)))
        ([buffer offset length-to-read]
         (refuse-by-length!)
         (count! (.read stream ^bytes buffer (int offset) (int length-to-read)))))
      (available [] (.available stream))
      (close [] (.close stream)))))

(defn- find-content-length [request]
  (some-> (get-in request [:headers "content-length"]) parse-long))

(defn limit-request-body
  "The request, its body readable up to max-body-bytes. A request without a
   body comes back as it is. Called again, the new limit takes the place of
   the last one, over the same count of bytes read."
  [request max-body-bytes]
  (if-let [arrived (or (:groundwork-bridge/body request)
                       (when-let [stream (:body request)]
                         {:stream stream :read (AtomicLong.) :length (find-content-length request)}))]
    (assoc request
           :groundwork-bridge/body arrived
           :body (make-limited-stream arrived max-body-bytes))
    request))

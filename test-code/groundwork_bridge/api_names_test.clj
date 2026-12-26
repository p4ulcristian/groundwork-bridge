(ns groundwork-bridge.api-names-test
  "The public names of bridge's api. Adding or removing one fails here,
   so the api changes on purpose."
  (:require
   [clojure.test :refer [deftest is]]
   [groundwork-bridge.api]))

(deftest the-api-names
  (is (= '#{settings-shape
           find-client-address
           make-rate-limited-ring-handler
           limit-request-body
           make-routes-for-messages
           start-server!
           stop-server!
           send-message-on-sse-line!
           send-message-on-ws-line!
           is-line-open?
           close-line!
           answer-message make-message-limiter
           make-server-routes-for-pages
           make-ring-handler-from-routes}
         (set (keys (ns-publics 'groundwork-bridge.api))))))

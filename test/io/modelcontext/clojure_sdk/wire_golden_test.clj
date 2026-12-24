(ns io.modelcontext.clojure-sdk.wire-golden-test
  "Golden wire shapes the server answers through the chan-server transport:
   initialize negotiation, ping, tools/list, tools/call result and tool
   error, the not-found errors and JSON-RPC errors. Every expected value is a
   literal, so a change of code, message or shape fails here."
  (:require [clojure.core.async :as async]
            [clojure.test :refer [deftest is testing]]
            [io.modelcontext.clojure-sdk.server :as server]
            [io.modelcontext.clojure-sdk.test-helper :as h]
            [jsonrpc4clj.requests :as jsonrpc.requests]
            [jsonrpc4clj.server :as jsonrpc.server]))

(def spec
  {:name "golden",
   :version "1.0.0",
   :tools
   [{:name "echo",
     :description "Echo input",
     :inputSchema {:type "object",
                   :properties {"message" {:type "string"}},
                   :required ["message"]},
     :handler (fn [{:keys [message]}] {:type "text", :text message})}
    {:name "boom",
     :description "Always fails",
     :inputSchema {:type "object"},
     :handler (fn [_] (throw (ex-info "kaboom" {})))}
    {:name "calc",
     :description "Structured output",
     :inputSchema {:type "object"},
     :outputSchema {:type "object", :properties {"result" {:type "number"}}},
     :handler (fn [_] {:result 42})}
    {:name "calc-text",
     :description "Text with an output schema",
     :inputSchema {:type "object"},
     :outputSchema {:type "object", :properties {"result" {:type "number"}}},
     :handler (fn [_] {:type "text", :text "42"})}],
   :prompts [{:name "p", :handler (fn [_] {:messages []})}],
   :resources [{:uri "file:///a.txt",
                :name "A",
                :handler (fn [uri] {:uri uri, :text "a"})}]})

(defn- exchange
  "Sends each request to a fresh server and answers the responses in order."
  [& requests]
  (let [context (server/create-context! spec)
        srv (server/chan-server)
        _join (server/start! srv context)
        answers (mapv (fn [[id method params]]
                        (async/put! (:input-ch srv)
                                    (jsonrpc.requests/request id method params))
                        (h/take-or-timeout (:output-ch srv) 1000))
                  requests)]
    (jsonrpc.server/shutdown srv)
    answers))

(defn- answer [id method params] (first (exchange [id method params])))

(defn- init-params
  [version]
  {:protocolVersion version,
   :capabilities {},
   :clientInfo {:name "c", :version "0"}})

(deftest initialize-golden
  (testing "a supported revision is answered as asked"
    (is (= {:jsonrpc "2.0",
            :id 1,
            :result {:protocolVersion "2024-11-05",
                     :capabilities {:tools {}, :resources {}, :prompts {}},
                     :serverInfo {:name "golden", :version "1.0.0"}}}
           (answer 1 "initialize" (init-params "2024-11-05"))))
    (is (= "2025-03-26"
           (get-in (answer 1 "initialize" (init-params "2025-03-26"))
                   [:result :protocolVersion]))))
  (testing "2025-06-18 is supported and answered as asked"
    (is (= "2025-06-18"
           (get-in (answer 1 "initialize" (init-params "2025-06-18"))
                   [:result :protocolVersion]))))
  (testing "an unknown or newer revision gets the server's newest"
    (is (= "2025-06-18"
           (get-in (answer 1 "initialize" (init-params "DRAFT-2025-v2"))
                   [:result :protocolVersion])))
    (is (= "2025-06-18"
           (get-in (answer 1 "initialize" (init-params "2025-11-25"))
                   [:result :protocolVersion])))))

(deftest ping-golden
  (is (= {:jsonrpc "2.0", :id 2, :result "pong"} (answer 2 "ping" {}))))

(deftest tools-list-golden
  (is
    (= {:jsonrpc "2.0",
        :id 3,
        :result {:tools
                 [{:name "echo",
                   :description "Echo input",
                   :inputSchema {:type "object",
                                 :properties {"message" {:type "string"}},
                                 :required ["message"]}}
                  {:name "boom",
                   :description "Always fails",
                   :inputSchema {:type "object"}}
                  {:name "calc",
                   :description "Structured output",
                   :inputSchema {:type "object"},
                   :outputSchema {:type "object",
                                  :properties {"result" {:type "number"}}}}
                  {:name "calc-text",
                   :description "Text with an output schema",
                   :inputSchema {:type "object"},
                   :outputSchema {:type "object",
                                  :properties {"result" {:type "number"}}}}]}}
       (answer 3 "tools/list" {}))))

(deftest tools-call-result-golden
  (is (=
        {:jsonrpc "2.0", :id 4, :result {:content [{:type "text", :text "hi"}]}}
        (answer 4 "tools/call" {:name "echo", :arguments {:message "hi"}})))
  (testing "a tool with an outputSchema answering a bare map"
    (is (= {:jsonrpc "2.0",
            :id 5,
            :result {:content [{:type "text", :text "{\"result\":42}"}],
                     :structuredContent {"result" 42}}}
           (answer 5 "tools/call" {:name "calc", :arguments {}}))))
  (testing
    "a tool with an outputSchema answering text carries no invented structuredContent"
    (is (= {:jsonrpc "2.0",
            :id 5,
            :result {:content [{:type "text", :text "42"}]}}
           (answer 5 "tools/call" {:name "calc-text", :arguments {}})))))

(deftest tools-call-is-shaped-for-the-negotiated-revision
  (testing "2025-06-18 is negotiated and its results carry structuredContent"
    (let [[init called] (exchange [1 "initialize" (init-params "2025-06-18")]
                                  [2 "tools/call"
                                   {:name "calc", :arguments {}}])]
      (is (= "2025-06-18" (get-in init [:result :protocolVersion])))
      (is (= {:jsonrpc "2.0",
              :id 2,
              :result {:content [{:type "text", :text "{\"result\":42}"}],
                       :structuredContent {"result" 42}}}
             called))))
  (testing "a revision without structuredContent gets content only"
    (doseq [revision ["2025-03-26" "2024-11-05"]]
      (let [[init called] (exchange [1 "initialize" (init-params revision)]
                                    [2 "tools/call"
                                     {:name "calc", :arguments {}}])]
        (is (= revision (get-in init [:result :protocolVersion])))
        (is (= {:jsonrpc "2.0",
                :id 2,
                :result {:content [{:type "text", :text "{\"result\":42}"}]}}
               called))))))

(deftest tools-call-tool-error-golden
  (is (= {:jsonrpc "2.0",
          :id 6,
          :result {:content [{:type "text", :text "Error: kaboom"}],
                   :isError true}}
         (answer 6 "tools/call" {:name "boom", :arguments {}}))))

(deftest not-found-errors-golden
  (testing "unknown tool"
    (is (= {:jsonrpc "2.0",
            :id 7,
            :error {:code -32602,
                    :message "Tool not found",
                    :data {:tool-name "nope"}}}
           (answer 7 "tools/call" {:name "nope", :arguments {}}))))
  (testing "unknown prompt"
    (is (= {:jsonrpc "2.0",
            :id 8,
            :error {:code -32602,
                    :message "Prompt not found",
                    :data {:prompt-name "nope"}}}
           (answer 8 "prompts/get" {:name "nope"}))))
  (testing "unknown resource"
    (is (= {:jsonrpc "2.0",
            :id 9,
            :error {:code -32002,
                    :message "Resource not found",
                    :data {:uri "file:///nope"}}}
           (answer 9 "resources/read" {:uri "file:///nope"})))))

(deftest jsonrpc-errors-golden
  (testing "unknown method"
    (is (= -32601 (get-in (answer 10 "no/such" {}) [:error :code]))))
  (testing "a method the server declares but does not implement"
    (is (= -32601
           (get-in (answer 11 "logging/setLevel" {:level "info"})
                   [:error :code])))))

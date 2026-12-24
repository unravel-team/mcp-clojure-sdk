(ns io.modelcontext.clojure-sdk.propolis-contract-test
  "The server's results checked against propolis.mcp.schema, and the error
  codes against propolis.core.errors."
  (:require [clojure.test :refer [deftest is testing]]
            [io.modelcontext.clojure-sdk.mcp.errors :as mcp.errors]
            [io.modelcontext.clojure-sdk.server :as server]
            [malli.core :as m]
            [propolis.core.errors :as errors]
            [propolis.mcp.schema :as schema]
            [propolis.mcp.revisions :as revisions]
            [io.modelcontext.clojure-sdk.specs :as specs]
            [jsonista.core :as json]))

(defn- valid?
  [contract revision value]
  (m/validate (schema/schema-for contract revision) value))

(def tool-with-output
  {:name "calc", :inputSchema {:type "object"}, :outputSchema {:type "object"}})

(deftest call-tool-results-are-valid-on-2025-06-18
  (testing "a map or :structuredContent answer carries it as an object"
    (doseq [response [{:result 42}
                      {:content [{:type "text", :text "x"}],
                       :structuredContent {:n 1}}]]
      (testing (pr-str response)
        (let [result (server/coerce-tool-response tool-with-output response)]
          (is (valid? :call-tool-result "2025-06-18" result))
          (is (map? (:structuredContent result)))))))
  (testing
    "content blocks carry no structuredContent: none was given, and
            {\"result\" content} cannot conform to the tool's outputSchema"
    (doseq [response [{:type "text", :text "42"}
                      [{:type "text", :text "a"} {:type "text", :text "b"}]
                      {:content [{:type "text", :text "x"}]}]]
      (testing (pr-str response)
        (let [result (server/coerce-tool-response tool-with-output response)]
          (is (valid? :call-tool-result "2025-06-18" result))
          (is (not (contains? result :structuredContent)))))))
  (testing "a tool without an outputSchema carries no structuredContent"
    (let [result (server/coerce-tool-response {:name "t"}
                                              {:type "text", :text "x"})]
      (is (valid? :call-tool-result "2024-11-05" result))
      (is (not (contains? result :structuredContent))))))

(deftest call-tool-results-are-valid-on-every-supported-revision
  (is (= ["2025-06-18" "2025-03-26" "2024-11-05"]
         specs/supported-protocol-versions))
  (doseq [revision specs/supported-protocol-versions
          response [{:result 42} {:type "text", :text "42"}
                    {:content [{:type "text", :text "x"}],
                     :structuredContent {:n 1}}]]
    (testing (str revision " " (pr-str response))
      (let [result
              (server/coerce-tool-response revision tool-with-output response)]
        (is (valid? :call-tool-result revision result))
        (is (= (and (revisions/feature? revision :structured-content)
                    (not (contains? response :type)))
               (contains? result :structuredContent)))))))

(deftest structured-content-keys-match-the-json-text
  (testing
    "namespaced and non-keyword keys are stringified as the JSON text writes them"
    (let [response {:a/b 1, :c {:d/e 2, :f [{:g/h 3}]}, 4 5}
          result (server/coerce-tool-response tool-with-output response)
          text (get-in result [:content 0 :text])]
      (is (= {"a/b" 1, "c" {"d/e" 2, "f" [{"g/h" 3}]}, "4" 5}
             (:structuredContent result)))
      (is (= (json/read-value text) (:structuredContent result)))))
  (testing "a handler's :structuredContent is stringified the same way"
    (let [result (server/coerce-tool-response tool-with-output
                                              {:content [{:type "text",
                                                          :text "x"}],
                                               :structuredContent {:n/m 1}})]
      (is (= {"n/m" 1} (:structuredContent result))))))

(deftest not-found-codes-follow-mcp
  (is (= (errors/code-of :jsonrpc/invalid-params)
         (:code (mcp.errors/by-key :tool-not-found))))
  (is (= (errors/code-of :jsonrpc/invalid-params)
         (:code (mcp.errors/by-key :prompt-not-found))))
  (is (= (errors/code-of :mcp/resource-not-found)
         (:code (mcp.errors/by-key :resource-not-found))))
  (is (not-any? #(contains? (mcp.errors/by-key %) :propolis/error)
                [:tool-not-found :prompt-not-found :resource-not-found])))

(ns io.modelcontext.clojure-sdk.mcp.errors
  "MCP error objects. Codes come from propolis: an unknown tool or prompt is
  invalid params (-32602), an unknown resource is the legacy MCP
  resource-not-found (-32002)."
  (:require [jsonrpc4clj.errors :as jsonrpc.errors]
            [propolis.core.errors :as errors]))

(set! *warn-on-reflection* true)

(defn- error-object
  [kind message]
  (errors/->error-object (errors/error kind {:message message})))

(def by-key
  (assoc jsonrpc.errors/by-key
    :tool-not-found (error-object :jsonrpc/invalid-params "Tool not found")
    :resource-not-found (error-object :mcp/resource-not-found
                                      "Resource not found")
    :prompt-not-found (error-object :jsonrpc/invalid-params
                                    "Prompt not found")))

(defn body
  "Returns a JSON-RPC error object with the code and, if provided, the message
  and data.

  `error-code` should be a keyword as per `by-key`."
  ([error-code data]
   (-> (by-key error-code)
       (assoc :data data)))
  ([error-code message data]
   (-> (by-key error-code)
       (assoc :message message)
       (assoc :data data))))

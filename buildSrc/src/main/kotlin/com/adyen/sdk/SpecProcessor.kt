package com.adyen.sdk

import groovy.json.JsonOutput
import groovy.json.JsonSlurper

object SpecProcessor {
    fun process(content: String): String {
        @Suppress("UNCHECKED_CAST")
        val json = JsonSlurper().parseText(content) as? MutableMap<String, Any>
            ?: return content

        // The generators read the specs as OpenAPI 3.0, so 3.1 null syntax must be rewritten before the relabel
        nullableTypesToOpenApi30(json)
        json["openapi"] = "3.0.0"

        @Suppress("UNCHECKED_CAST")
        val paths = json["paths"] as? Map<String, Any>
        // Webhooks and notifications do not have 'paths', so we skip them
        paths?.values?.forEach { endpoint ->
            (endpoint as? Map<*, *>)?.values?.forEach { httpMethod ->
                @Suppress("UNCHECKED_CAST")
                (httpMethod as? MutableMap<String, Any>)?.let { methodDetails ->
                    methodDetails["x-methodName"]?.let {
                        methodDetails["operationId"] = it
                    }
                }
            }
        }

        return JsonOutput.prettyPrint(JsonOutput.toJson(json))
    }

    /**
     * Shortcut until the generation reads the specs as real OpenAPI 3.1: rewrites `"type": ["string", "null"]` to
     * the 3.0 form `"type": "string", "nullable": true`, because a type list read as 3.0 loses its type (`Object`).
     * Any other type list cannot be written in 3.0 and is left as it is.
     */
    private fun nullableTypesToOpenApi30(node: Any?) {
        when (node) {
            is MutableMap<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                val map = node as MutableMap<String, Any?>
                val types = map["type"]
                if (types is List<*>) {
                    (types.singleOrNull { it != "null" } as? String)?.let { type ->
                        map["type"] = type
                        if ("null" in types) map["nullable"] = true
                    }
                }
                map.values.forEach { nullableTypesToOpenApi30(it) }
            }
            is List<*> -> node.forEach { nullableTypesToOpenApi30(it) }
        }
    }
}

package com.adyen.sdk

import groovy.json.JsonOutput
import groovy.json.JsonSlurper

object SpecProcessor {
    fun process(content: String): String {
        @Suppress("UNCHECKED_CAST")
        val json = JsonSlurper().parseText(content) as? MutableMap<String, Any>
            ?: return content

        // The generators read the specs as OpenAPI 3.0, so 3.1 null syntax must be rewritten before the relabel
        NullableTypeLists.toOpenApi30(json)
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
}

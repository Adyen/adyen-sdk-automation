package com.adyen.sdk

import groovy.json.JsonOutput
import groovy.json.JsonSlurper

object SpecProcessor {
    fun process(content: String): String {
        @Suppress("UNCHECKED_CAST")
        val json = JsonSlurper().parseText(content) as? MutableMap<String, Any>
            ?: return content

        // The generators read the specs as OpenAPI 3.0
        OpenApi30Converter.convert(json)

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
            markPatchRequestBody(json, endpoint as? Map<*, *>)
        }

        return JsonOutput.prettyPrint(JsonOutput.toJson(json))
    }

    // PATCH leaves omitted fields unchanged, so templates must be able to skip default values in these models
    private fun markPatchRequestBody(json: Map<String, Any>, endpoint: Map<*, *>?) {
        val operation = endpoint?.get("patch") as? Map<*, *>
        val requestBody = operation?.get("requestBody") as? Map<*, *>
        val content = requestBody?.get("content") as? Map<*, *>
        val schemas = (json["components"] as? Map<*, *>)?.get("schemas") as? Map<*, *>

        content?.values?.forEach { mediaType ->
            val schema = (mediaType as? Map<*, *>)?.get("schema") as? Map<*, *>
            // OpenApi30Converter wraps a nullable reference in allOf
            val wrapped = (schema?.get("allOf") as? List<*>)?.singleOrNull() as? Map<*, *>
            val reference = (schema?.get("\$ref") ?: wrapped?.get("\$ref")) as? String
            val name = reference?.substringAfterLast("/")
            @Suppress("UNCHECKED_CAST")
            (schemas?.get(name) as? MutableMap<String, Any>)?.put("x-patch-request-body", true)
        }
    }
}

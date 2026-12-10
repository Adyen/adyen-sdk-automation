package com.adyen.sdk

import groovy.json.JsonOutput

/**
 * Short-term workaround until the generation reads the specs as real OpenAPI 3.1.
 *
 * The specs are OpenAPI 3.1, but the generators read them as OpenAPI 3.0 (SpecProcessor only relabels the version).
 * OpenAPI 3.0 has no type lists, so a field written as `"type": ["string", "null"]` loses its type and is generated
 * as `Object` / `any`. This rewrites it to the 3.0 form `"type": "string", "nullable": true`.
 *
 * - Only a list of exactly one schema type followed by `"null"` is rewritten. Any other list under `type` is an error
 *   that names its location, because 3.0 cannot express it.
 * - Example data (`example`, `examples`) is left as it is. Keys inside maps of names (`properties`, `schemas`, ...)
 *   are names, so a property called `example` is still converted.
 *
 * Remove this file together with the 3.0.0 relabel when the generation moves to OpenAPI 3.1.
 */
object NullableTypeLists {
    private val schemaTypes = setOf("string", "number", "integer", "boolean", "array", "object")

    // Keys whose value is example data, not a schema: never rewritten or checked
    private val exampleKeys = setOf("example", "examples")

    // Maps whose keys are names chosen by the spec author (a property called "example" is still a schema)
    private val nameMapKeys = setOf(
        "properties", "patternProperties", "\$defs", "dependentSchemas", "schemas", "responses", "headers",
        "parameters", "requestBodies", "pathItems", "callbacks", "webhooks", "encoding"
    )

    fun toOpenApi30(spec: MutableMap<String, Any>) = convert(spec, "")

    private fun convert(node: Any?, path: String, keysAreNames: Boolean = false) {
        when (node) {
            is MutableMap<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                val map = node as MutableMap<String, Any?>
                if (!keysAreNames) {
                    (map["type"] as? List<*>)?.let { types ->
                        val type = schemaTypes.find { types == listOf(it, "null") }
                        requireNotNull(type) {
                            "Unsupported \"type\" ${JsonOutput.toJson(types)} at $path: expected [\"<type>\", \"null\"]"
                        }
                        map["type"] = type
                        map["nullable"] = true
                    }
                }
                map.forEach { (key, value) ->
                    if (keysAreNames || key !in exampleKeys) {
                        convert(value, "$path/$key", !keysAreNames && key in nameMapKeys)
                    }
                }
            }
            is List<*> -> node.forEachIndexed { index, item -> convert(item, "$path/$index") }
        }
    }
}

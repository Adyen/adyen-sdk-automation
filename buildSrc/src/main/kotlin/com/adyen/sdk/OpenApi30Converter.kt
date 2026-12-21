package com.adyen.sdk

/**
 * Short-term workaround until the generation reads the specs as real OpenAPI 3.1.
 *
 * The specs are OpenAPI 3.1, but the generators read them as OpenAPI 3.0. OpenAPI 3.0 has no type lists, so a field
 * written as `"type": ["string", "null"]` would lose its type and be generated as `Object` / `any`. This rewrites it
 * to the 3.0 form `"type": "string", "nullable": true` and relabels the spec as `3.0.0`. Nullable references are
 * wrapped in `allOf` so OpenAPI 3.0 readers do not discard `nullable` and other siblings of `$ref`.
 *
 * Our API guidelines only allow null in request bodies (PATCH, to remove a value), never in query parameters,
 * headers, responses or webhooks. So type lists are only converted in the model schemas (`components/schemas`) and
 * in request bodies. A type list anywhere else, or in another form, stops the generation with its location.
 *
 * Remove this class when the generation moves to OpenAPI 3.1.
 */
object OpenApi30Converter {
    private val SCHEMA_TYPES = setOf("string", "number", "integer", "boolean", "array", "object")
    private val COMPOSITION_KEYS = listOf("allOf", "oneOf", "anyOf")

    // Safeguard for the recursive walks
    private const val MAX_DEPTH = 1000

    fun convert(spec: MutableMap<String, Any>) {
        val root = Node(spec, "")
        convertComponents(root["components"])
        convertPathRequestBodies(root["paths"])
        failOnTypeListsLeft(root)
        spec["openapi"] = "3.0.0"
    }

    private fun convertComponents(components: Node) {
        components["schemas"].children().forEach { convertSchema(it) }
        components["requestBodies"].children().forEach { convertRequestBody(it) }
    }

    // Every operation of every path; the other entries of a path item have no requestBody
    private fun convertPathRequestBodies(paths: Node) {
        paths.children()
            .flatMap { it.children() }
            .forEach { operation -> convertRequestBody(operation["requestBody"]) }
    }

    // A request body has a schema per media type
    private fun convertRequestBody(body: Node) {
        body["content"].children().forEach { content -> convertSchema(content["schema"]) }
    }

    // Converts the schema's own type, then its fields, list items, map values and allOf/oneOf/anyOf members
    private fun convertSchema(schema: Node, depth: Int = 0) {
        checkDepth(depth, schema.path)
        val fields = schema.asMutableMap() ?: return

        convertNullableType(fields, schema.path)
        convertNullableReference(fields)

        val subSchemas = buildList {
            addAll(schema["properties"].children())
            add(schema["items"])
            add(schema["additionalProperties"])
            COMPOSITION_KEYS.forEach { addAll(schema[it].children()) }
        }
        subSchemas.forEach { convertSchema(it, depth + 1) }
    }

    private fun convertNullableType(schema: MutableMap<String, Any?>, path: String) {
        val types = schema["type"] as? List<*> ?: return
        val baseType = requireNotNull(extractNullableType(types)) {
            "Unsupported \"type\" $types at $path: expected [\"<type>\", \"null\"]"
        }
        schema["type"] = baseType
        schema["nullable"] = true
    }

    private fun convertNullableReference(schema: MutableMap<String, Any?>) {
        if (schema["nullable"] != true) return
        val reference = schema["\$ref"] as? String ?: return
        val members = schema["allOf"] as? List<*> ?: emptyList<Any>()
        schema["allOf"] = listOf(mutableMapOf("\$ref" to reference)) + members
        schema.remove("\$ref")
    }

    // A nullable type list is one schema type plus "null", in either order
    private fun extractNullableType(types: List<*>): String? {
        if (types.size != 2 || "null" !in types) return null
        return types.filterIsInstance<String>().singleOrNull { it in SCHEMA_TYPES }
    }

    // Any type list still in the spec is in a place this class does not convert: stop instead of generating Object
    private fun failOnTypeListsLeft(node: Node, depth: Int = 0) {
        checkDepth(depth, node.path)
        val type = node["type"].value
        require(type !is List<*>) {
            "Unsupported \"type\" $type at ${node.path}: " +
                "type lists are only converted in components/schemas and request bodies"
        }
        node.children().forEach { failOnTypeListsLeft(it, depth + 1) }
    }

    private fun checkDepth(depth: Int, path: String) {
        require(depth <= MAX_DEPTH) { "Spec is nested deeper than $MAX_DEPTH levels at $path" }
    }

    // A value in the spec together with its location, so locations never have to be built by hand
    private class Node(val value: Any?, val path: String) {
        operator fun get(key: String) = Node((value as? Map<*, *>)?.get(key), "$path/$key")

        @Suppress("UNCHECKED_CAST")
        fun asMutableMap(): MutableMap<String, Any?>? = value as? MutableMap<String, Any?>

        fun children(): List<Node> = when (value) {
            is Map<*, *> -> value.map { (key, child) -> Node(child, "$path/$key") }
            is List<*> -> value.mapIndexed { index, child -> Node(child, "$path/$index") }
            else -> emptyList()
        }
    }
}

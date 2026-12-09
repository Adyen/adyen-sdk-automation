package com.adyen.sdk

import groovy.json.JsonSlurper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SpecProcessorTest {

    @Test
    fun `replaces openapi version and operationId`() {
        val input = """
            {
              "openapi": "3.1.0",
              "paths": {
                "/test": {
                  "post": {
                    "operationId": "post-test",
                    "x-methodName": "myCustomMethod"
                  }
                }
              }
            }
        """.trimIndent()

        val result = SpecProcessor.process(input)

        assertThat(result).contains("\"openapi\": \"3.0.0\"")
        assertThat(result).contains("\"operationId\": \"myCustomMethod\"")
    }

    @Test
    fun `handles specs without paths`() {
        val input = """
            {
              "openapi": "3.1.0",
              "info": {
                "title": "Webhook"
              }
            }
        """.trimIndent()

        val result = SpecProcessor.process(input)

        assertThat(result).contains("\"openapi\": \"3.0.0\"")
        assertThat(result).contains("\"title\": \"Webhook\"")
    }

    @Test
    fun `handles invalid or empty JSON`() {
        val input = "[]"
        val result = SpecProcessor.process(input)
        assertThat(result).isEqualTo(input)
    }

    @Test
    fun `handles x-methodName absence`() {
        val input = """
            {
              "openapi": "3.1.0",
              "paths": {
                "/test": {
                  "post": {
                    "operationId": "post-test"
                  }
                }
              }
            }
        """.trimIndent()

        val result = SpecProcessor.process(input)

        assertThat(result).contains("\"openapi\": \"3.0.0\"")
        assertThat(result).contains("\"operationId\": \"post-test\"")
    }

    @Suppress("UNCHECKED_CAST")
    private fun processedSchema(schema: String, name: String = "Model"): Map<String, Any?> {
        val result = SpecProcessor.process("""{"openapi": "3.1.0", "components": {"schemas": {"$name": $schema}}}""")
        val json = JsonSlurper().parseText(result) as Map<String, Any?>
        return ((json["components"] as Map<String, Any?>)["schemas"] as Map<String, Any?>)[name] as Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.property(name: String) = (this["properties"] as Map<String, Any?>)[name] as Map<String, Any?>

    @Test
    fun `nullable type list becomes a single type with nullable true`() {
        // The two shapes of ThemeUpdateRequest.name and InPersonDonationSettingsUpdate.promptTimeoutMs (Management v3)
        val schema = processedSchema(
            """
            {
              "type": "object",
              "properties": {
                "name": {"type": ["string", "null"], "description": "The name of the theme."},
                "promptTimeoutMs": {"type": ["null", "integer"], "format": "int64"},
                "merchantAccounts": {"type": ["array", "null"], "items": {"type": "string"}}
              }
            }
            """
        )

        assertThat(schema.property("name")).isEqualTo(
            mapOf("type" to "string", "nullable" to true, "description" to "The name of the theme.")
        )
        assertThat(schema.property("promptTimeoutMs")).isEqualTo(
            mapOf("type" to "integer", "nullable" to true, "format" to "int64")
        )
        assertThat(schema.property("merchantAccounts")).isEqualTo(
            mapOf("type" to "array", "nullable" to true, "items" to mapOf("type" to "string"))
        )
    }

    @Test
    fun `fields that are not nullable type lists are left unchanged`() {
        val schema = processedSchema(
            """
            {
              "type": "object",
              "properties": {
                "plain": {"type": "string"},
                "legacy": {"type": "integer", "nullable": true},
                "reference": {"${'$'}ref": "#/components/schemas/Other"},
                "oneValue": {"type": ["boolean"]}
              }
            }
            """
        )

        assertThat(schema.property("plain")).isEqualTo(mapOf("type" to "string"))
        assertThat(schema.property("legacy")).isEqualTo(mapOf("type" to "integer", "nullable" to true))
        assertThat(schema.property("reference")).isEqualTo(mapOf("\$ref" to "#/components/schemas/Other"))
        assertThat(schema.property("oneValue")).isEqualTo(mapOf("type" to "boolean"))
    }

    @Test
    fun `enum values of a nullable field are kept as they are`() {
        val schema = processedSchema(
            """{"type": "object", "properties": {"status": {"type": ["string", "null"], "enum": ["active", "inactive"]}}}"""
        )

        assertThat(schema.property("status")).isEqualTo(
            mapOf("type" to "string", "nullable" to true, "enum" to listOf("active", "inactive"))
        )
    }

    @Test
    fun `nullable type lists are converted wherever a schema can appear`() {
        val result = SpecProcessor.process(
            """
            {
              "openapi": "3.1.0",
              "paths": {
                "/themes": {
                  "post": {
                    "parameters": [{"name": "limit", "in": "query", "schema": {"type": ["integer", "null"]}}],
                    "requestBody": {"content": {"application/json": {"schema": {"type": ["string", "null"]}}}}
                  }
                }
              },
              "components": {
                "schemas": {
                  "Model": {
                    "type": "object",
                    "additionalProperties": {"type": ["number", "null"]},
                    "properties": {
                      "list": {"type": "array", "items": {"type": ["string", "null"]}},
                      "choice": {"oneOf": [{"type": ["boolean", "null"]}]},
                      "nested": {"type": "object", "properties": {"inner": {"type": ["string", "null"]}}}
                    }
                  }
                }
              }
            }
            """
        )

        assertThat(result).doesNotContain("\"null\"")
        assertThat(Regex("\"nullable\": true").findAll(result).count()).isEqualTo(6)
    }

    @Test
    fun `fields named like keywords are converted too`() {
        val schema = processedSchema(
            """
            {
              "type": "object",
              "properties": {
                "type": {"type": ["string", "null"]},
                "default": {"type": ["string", "null"]},
                "example": {"type": ["string", "null"]},
                "properties": {"type": "object", "properties": {"enum": {"type": ["string", "null"]}}}
              }
            }
            """
        )

        val nullableString = mapOf("type" to "string", "nullable" to true)
        assertThat(schema.property("type")).isEqualTo(nullableString)
        assertThat(schema.property("default")).isEqualTo(nullableString)
        assertThat(schema.property("example")).isEqualTo(nullableString)
        assertThat(schema.property("properties").property("enum")).isEqualTo(nullableString)
    }

    @Test
    fun `type list that OpenAPI 3_0 cannot express is left unchanged`() {
        val schema = processedSchema(
            """
            {
              "type": "object",
              "properties": {
                "amount": {"type": ["string", "integer", "null"]},
                "nothing": {"type": ["null"]}
              }
            }
            """
        )

        assertThat(schema.property("amount")).isEqualTo(mapOf("type" to listOf("string", "integer", "null")))
        assertThat(schema.property("nothing")).isEqualTo(mapOf("type" to listOf("null")))
    }

    @Test
    fun `type list whose entry is not text is left unchanged`() {
        val schema = processedSchema(
            """
            {
              "type": "object",
              "example": {"type": [{"brand": "visa"}]},
              "properties": {"amount": {"type": [5, "null"]}}
            }
            """
        )

        assertThat(schema["example"]).isEqualTo(mapOf("type" to listOf(mapOf("brand" to "visa"))))
        assertThat(schema.property("amount")).isEqualTo(mapOf("type" to listOf(5, "null")))
    }

    @Test
    fun `example data is scanned like the rest of the file`() {
        val schema = processedSchema(
            """
            {
              "type": "object",
              "example": {"type": ["visa", "mc"]},
              "properties": {"filter": {"type": "object", "default": {"type": ["visa", "null"]}}}
            }
            """
        )

        assertThat(schema["example"]).isEqualTo(mapOf("type" to listOf("visa", "mc")))
        // Known trade-off of scanning the whole file: a sample value shaped like a nullable type is rewritten too
        assertThat(schema.property("filter")["default"]).isEqualTo(mapOf("type" to "visa", "nullable" to true))
    }
}

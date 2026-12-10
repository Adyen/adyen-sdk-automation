package com.adyen.sdk

import groovy.json.JsonSlurper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

// Tests of the IEX-4786 workaround, run through SpecProcessor.process so the call from SpecProcessor is covered too
class NullableTypeListsTest {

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
                "promptTimeoutMs": {"type": ["integer", "null"], "format": "int64"},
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
                "reference": {"${'$'}ref": "#/components/schemas/Other"}
              }
            }
            """
        )

        assertThat(schema.property("plain")).isEqualTo(mapOf("type" to "string"))
        assertThat(schema.property("legacy")).isEqualTo(mapOf("type" to "integer", "nullable" to true))
        assertThat(schema.property("reference")).isEqualTo(mapOf("\$ref" to "#/components/schemas/Other"))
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
    fun `type list in another form fails with its location`() {
        assertThatThrownBy {
            processedSchema("""{"type": "object", "properties": {"amount": {"type": ["string", "integer"]}}}""")
        }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage(
                "Unsupported \"type\" [\"string\",\"integer\"] at /components/schemas/Model/properties/amount: " +
                    "expected [\"<type>\", \"null\"]"
            )
    }

    @Test
    fun `only a type followed by null is accepted as a type list`() {
        listOf(
            """["string", "integer", "null"]""",
            """["string", "null", "null"]""",
            """["string", "string"]""",
            """["null", "string"]""",
            """["null", "null"]""",
            """["string"]""",
            """["null"]""",
            """[]""",
            """["visa", "null"]""",
            """[5, "null"]"""
        ).forEach { types ->
            assertThatThrownBy { processedSchema("""{"type": "object", "properties": {"field": {"type": $types}}}""") }
                .`as`(types)
                .isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `example data is left as it is`() {
        val result = SpecProcessor.process(
            """
            {
              "openapi": "3.1.0",
              "paths": {
                "/pay": {
                  "post": {
                    "requestBody": {"content": {"application/json": {
                      "schema": {"type": ["string", "null"]},
                      "examples": {"card": {"value": {"type": ["visa", "mc"], "brand": {"type": ["string", "null"]}}}}
                    }}}
                  }
                }
              },
              "components": {
                "schemas": {
                  "Model": {"type": "object", "example": {"type": ["visa", "null"]}}
                },
                "examples": {"other": {"value": {"type": ["string", "integer"]}}}
              }
            }
            """
        )

        // Only the request body schema is rewritten; the three examples keep their lists and cause no error
        assertThat(result).contains("\"mc\"").contains("\"visa\"")
        assertThat(Regex("\"nullable\": true").findAll(result).count()).isEqualTo(1)
        assertThat(result).contains("\"integer\"")
    }

    @Test
    fun `schemas named like example keys are still converted`() {
        val result = SpecProcessor.process(
            """
            {
              "openapi": "3.1.0",
              "components": {
                "schemas": {
                  "example": {"type": ["string", "null"]},
                  "Model": {"type": "object", "properties": {"examples": {"type": ["integer", "null"]}}}
                },
                "headers": {"example": {"schema": {"type": ["boolean", "null"]}}}
              }
            }
            """
        )

        assertThat(result).doesNotContain("\"null\"")
        assertThat(Regex("\"nullable\": true").findAll(result).count()).isEqualTo(3)
    }
}

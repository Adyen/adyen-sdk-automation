package com.adyen.sdk

import groovy.json.JsonSlurper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

// Run through SpecProcessor.process, so the call from SpecProcessor is covered too
class OpenApi30ConverterTest {

    @Suppress("UNCHECKED_CAST")
    private fun processedSchema(schema: String, name: String = "Model"): Map<String, Any?> {
        val result = SpecProcessor.process("""{"openapi": "3.1.0", "components": {"schemas": {"$name": $schema}}}""")
        val json = JsonSlurper().parseText(result) as Map<String, Any?>
        return ((json["components"] as Map<String, Any?>)["schemas"] as Map<String, Any?>)[name] as Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.property(name: String) = (this["properties"] as Map<String, Any?>)[name] as Map<String, Any?>

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `injected reference member can be modified before serialization`() {
        val schema = mutableMapOf<String, Any>("\$ref" to "#/components/schemas/Hardware", "nullable" to true)
        val spec = mutableMapOf<String, Any>("components" to mapOf("schemas" to mapOf("Model" to schema)))

        OpenApi30Converter.convert(spec)

        val reference = (schema["allOf"] as List<MutableMap<String, Any?>>).single()
        reference["description"] = "Added by a later processing step."

        assertThat(reference).isEqualTo(
            mapOf(
                "\$ref" to "#/components/schemas/Hardware",
                "description" to "Added by a later processing step."
            )
        )
    }

    @Test
    fun `nullable reference becomes allOf while preserving its sibling keywords`() {
        val schema = processedSchema(
            """
            {
              "type": "object",
              "properties": {
                "hardware": {
                  "${'$'}ref": "#/components/schemas/Hardware",
                  "nullable": true,
                  "description": "Settings for terminal hardware features.",
                  "readOnly": false,
                  "x-setting": "hardware"
                }
              }
            }
            """
        )

        assertThat(schema.property("hardware")).isEqualTo(
            mapOf(
                "allOf" to listOf(mapOf("\$ref" to "#/components/schemas/Hardware")),
                "nullable" to true,
                "description" to "Settings for terminal hardware features.",
                "readOnly" to false,
                "x-setting" to "hardware"
            )
        )
    }

    @Test
    fun `nullable reference preserves existing composition members`() {
        val schema = processedSchema(
            """
            {
              "type": "object",
              "properties": {
                "hardware": {
                  "${'$'}ref": "#/components/schemas/Hardware",
                  "nullable": true,
                  "allOf": [{"maxProperties": 3}],
                  "anyOf": [{"type": "object"}]
                }
              }
            }
            """
        )

        assertThat(schema.property("hardware")).isEqualTo(
            mapOf(
                "allOf" to listOf(mapOf("\$ref" to "#/components/schemas/Hardware"), mapOf("maxProperties" to 3)),
                "anyOf" to listOf(mapOf("type" to "object")),
                "nullable" to true
            )
        )
    }

    @Test
    fun `non nullable references and nullable arrays are left unchanged`() {
        val schema = processedSchema(
            """
            {
              "type": "object",
              "properties": {
                "reference": {"${'$'}ref": "#/components/schemas/Other", "nullable": false},
                "gratuities": {
                  "type": "array",
                  "nullable": true,
                  "items": {"${'$'}ref": "#/components/schemas/Gratuity"}
                }
              }
            }
            """
        )

        assertThat(schema.property("reference")).isEqualTo(mapOf("\$ref" to "#/components/schemas/Other", "nullable" to false))
        assertThat(schema.property("gratuities")).isEqualTo(
            mapOf("type" to "array", "nullable" to true, "items" to mapOf("\$ref" to "#/components/schemas/Gratuity"))
        )
    }

    @Test
    fun `nullable references are converted in nested schemas and request bodies only`() {
        val nullable = """{"${'$'}ref": "#/components/schemas/Other", "nullable": true}"""
        val result = SpecProcessor.process(
            """
            {
              "openapi": "3.1.0",
              "components": {
                "schemas": {
                  "Model": {
                    "type": "object",
                    "additionalProperties": $nullable,
                    "properties": {
                      "list": {"type": "array", "items": $nullable},
                      "choice": {"oneOf": [$nullable], "anyOf": [$nullable], "allOf": [$nullable]}
                    },
                    "example": $nullable
                  }
                },
                "requestBodies": {"B": {"content": {"application/json": {"schema": $nullable}}}},
                "responses": {"R": {"content": {"application/json": {"schema": $nullable}}}}
              },
              "paths": {
                "/test": {
                  "patch": {
                    "requestBody": {"content": {"application/json": {"schema": $nullable}}},
                    "parameters": [{"name": "q", "in": "query", "schema": $nullable}]
                  }
                }
              }
            }
            """
        )

        assertThat(Regex("\"allOf\": \\[").findAll(result).count()).isEqualTo(8)
        assertThat(Regex("\"nullable\": true").findAll(result).count()).isEqualTo(10)
    }

    @Test
    fun `converting a nullable reference twice does not add another wrapper`() {
        val input = """
            {
              "openapi": "3.1.0",
              "components": {"schemas": {"Model": {
                "type": "object",
                "properties": {"hardware": {"${'$'}ref": "#/components/schemas/Hardware", "nullable": true}}
              }}}
            }
        """.trimIndent()
        val converted = SpecProcessor.process(input)

        assertThat(SpecProcessor.process(converted)).isEqualTo(converted)
    }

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
    fun `nullable type lists are converted in models and request bodies`() {
        val result = SpecProcessor.process(
            """
            {
              "openapi": "3.1.0",
              "paths": {
                "/themes": {
                  "post": {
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
        assertThat(Regex("\"nullable\": true").findAll(result).count()).isEqualTo(5)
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
                "Unsupported \"type\" [string, integer] at /components/schemas/Model/properties/amount: " +
                    "expected [\"<type>\", \"null\"]"
            )
    }

    @Test
    fun `null may come first in the type list`() {
        val schema = processedSchema("""{"type": "object", "properties": {"name": {"type": ["null", "string"]}}}""")

        assertThat(schema.property("name")).isEqualTo(mapOf("type" to "string", "nullable" to true))
    }

    @Test
    fun `only one schema type plus null is accepted as a type list`() {
        listOf(
            """["string", "integer", "null"]""",
            """["string", "null", "null"]""",
            """["string", "string"]""",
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
    fun `components request bodies are converted`() {
        val result = SpecProcessor.process(
            """
            {
              "openapi": "3.1.0",
              "components": {
                "requestBodies": {"B": {"content": {"application/json": {"schema": {"type": ["string", "null"]}}}}}
              }
            }
            """
        )

        assertThat(result).doesNotContain("\"null\"")
        assertThat(result).contains("\"nullable\": true")
    }

    @Test
    fun `a type list in a place that is not converted fails with its location`() {
        val nullable = """{"type": ["string", "null"]}"""
        val content = """{"application/json": {"schema": $nullable}}"""
        mapOf(
            """{"paths": {"/a": {"get": {"parameters": [{"name": "q", "in": "query", "schema": $nullable}]}}}}""" to
                "/paths//a/get/parameters/0/schema",
            """{"paths": {"/a": {"get": {"responses": {"200": {"content": $content}}}}}}""" to
                "/paths//a/get/responses/200/content/application/json/schema",
            """{"components": {"responses": {"R": {"headers": {"H": {"schema": $nullable}}}}}}""" to
                "/components/responses/R/headers/H/schema",
            """{"webhooks": {"w": {"post": {"requestBody": {"content": $content}}}}}""" to
                "/webhooks/w/post/requestBody/content/application/json/schema",
            """{"components": {"schemas": {"S": {"prefixItems": [$nullable]}}}}""" to
                "/components/schemas/S/prefixItems/0",
            """{"components": {"schemas": {"S": {"not": {"type": ["string", "integer"]}}}}}""" to
                "/components/schemas/S/not",
            """{"components": {"schemas": {"S": {"example": {"type": ["visa", "mc"]}}}}}""" to
                "/components/schemas/S/example"
        ).forEach { (spec, location) ->
            assertThatThrownBy { SpecProcessor.process(spec.replaceFirst("{", """{"openapi": "3.1.0", """)) }
                .`as`(location)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("at $location: type lists are only converted in")
        }
    }

    @Test
    fun `schemas named like keywords are still converted`() {
        val result = SpecProcessor.process(
            """
            {
              "openapi": "3.1.0",
              "components": {
                "schemas": {
                  "example": {"type": ["string", "null"]},
                  "Model": {"type": "object", "properties": {"examples": {"type": ["integer", "null"]}}}
                },
                "requestBodies": {
                  "default": {"content": {"application/json": {"schema": {"type": ["boolean", "null"]}}}}
                }
              }
            }
            """
        )

        assertThat(result).doesNotContain("\"null\"")
        assertThat(Regex("\"nullable\": true").findAll(result).count()).isEqualTo(3)
    }

    @Test
    fun `spec nested deeper than the limit fails with its location`() {
        val deep = "{\"properties\": {\"a\": ".repeat(1001) + "{}" + "}}".repeat(1001)

        assertThatThrownBy { processedSchema(deep) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageStartingWith("Spec is nested deeper than 1000 levels at /components/schemas/Model/properties/a/")
    }
}

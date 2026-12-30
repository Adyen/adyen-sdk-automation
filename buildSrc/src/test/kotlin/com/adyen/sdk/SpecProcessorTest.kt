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

    @Test
    fun `marks only the request body of PATCH operations`() {
        val input = """
            {
              "openapi": "3.1.0",
              "paths": {
                "/sweeps": {
                  "post": {
                    "requestBody": {"content": {"application/json": {"schema": {"${'$'}ref": "#/components/schemas/CreateSweep"}}}}
                  },
                  "patch": {
                    "requestBody": {"content": {"application/json": {"schema": {"${'$'}ref": "#/components/schemas/UpdateSweep"}}}}
                  }
                }
              },
              "components": {"schemas": {"CreateSweep": {"type": "object"}, "UpdateSweep": {"type": "object"}}}
            }
        """.trimIndent()

        val json = JsonSlurper().parseText(SpecProcessor.process(input)) as Map<*, *>
        val schemas = (json["components"] as Map<*, *>)["schemas"] as Map<*, *>

        assertThat(schemas["UpdateSweep"]).isEqualTo(mapOf("type" to "object", "x-patch-request-body" to true))
        assertThat(schemas["CreateSweep"]).isEqualTo(mapOf("type" to "object"))
    }

    @Test
    fun `marks a nullable request body of PATCH operations`() {
        val input = """
            {
              "openapi": "3.1.0",
              "paths": {
                "/sweeps": {
                  "patch": {
                    "requestBody": {"content": {"application/json": {"schema": {"${'$'}ref": "#/components/schemas/UpdateSweep", "nullable": true}}}}
                  }
                }
              },
              "components": {"schemas": {"UpdateSweep": {"type": "object"}}}
            }
        """.trimIndent()

        val json = JsonSlurper().parseText(SpecProcessor.process(input)) as Map<*, *>
        val schemas = (json["components"] as Map<*, *>)["schemas"] as Map<*, *>

        assertThat(schemas["UpdateSweep"]).isEqualTo(mapOf("type" to "object", "x-patch-request-body" to true))
    }
}

package com.adyen.sdk

import groovy.json.JsonOutput
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.openapitools.codegen.DefaultGenerator
import org.openapitools.codegen.config.CodegenConfigurator
import org.openapitools.codegen.config.GlobalSettings
import java.nio.file.Files
import java.nio.file.Path

class AdyenPhpCodegenTest {

    private fun generateWrapper(
        outputDir: Path,
        discriminator: String,
        mapping: Map<String, String>,
        variants: List<Pair<String, List<String>?>>
    ): String {
        val schemas = linkedMapOf<String, Any>(
            "Container" to mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "item" to mapOf(
                        "discriminator" to mapOf(
                            "propertyName" to discriminator,
                            "mapping" to mapping.mapValues { "#/components/schemas/${it.value}" }
                        ),
                        "oneOf" to variants.map { (name, _) -> mapOf("\$ref" to "#/components/schemas/$name") }
                    )
                )
            )
        )
        variants.forEach { (name, enumValues) ->
            val prop = mutableMapOf<String, Any>("type" to "string")
            if (enumValues != null) prop["enum"] = enumValues
            schemas[name] = mapOf("type" to "object", "properties" to mapOf(discriminator to prop))
        }

        val specFile = outputDir.resolve("spec.json")
        Files.writeString(
            specFile,
            JsonOutput.toJson(
                mapOf(
                    "openapi" to "3.0.3",
                    "info" to mapOf("title" to "Test", "version" to "1"),
                    "paths" to emptyMap<String, Any>(),
                    "components" to mapOf("schemas" to schemas)
                )
            )
        )

        val configurator = CodegenConfigurator().apply {
            setGeneratorName("com.adyen.sdk.AdyenPhpCodegen")
            setInputSpec(specFile.toString())
            setOutputDir(outputDir.toString())
            setModelPackage("Model\\Test")
            setApiPackage("Service\\Test")
            setValidateSpec(false)
            addAdditionalProperty("variableNamingConvention", "camelCase")
            addAdditionalProperty("invokerPackage", "Adyen")
            addAdditionalProperty("packageName", "Adyen")
            addGlobalProperty("models", "")
            addGlobalProperty("modelDocs", "false")
            addGlobalProperty("modelTests", "false")
        }

        try {
            DefaultGenerator(false).opts(configurator.toClientOptInput()).generate()
        } finally {
            GlobalSettings.reset()
        }

        return Files.readString(outputDir.resolve("lib/Model/Test/ContainerItem.php"))
    }

    @Test
    fun `merges discriminator enum values across oneOf variants`(@TempDir tempDir: Path) {
        val php = generateWrapper(
            tempDir,
            discriminator = "taxCountryCode",
            mapping = mapOf("BR" to "BrTax", "IN" to "InTax"),
            variants = listOf("BrTax" to listOf("BR"), "InTax" to listOf("IN"))
        )

        assertThat(php)
            .contains("const TAX_COUNTRY_CODE_BR = 'BR';")
            .contains("const TAX_COUNTRY_CODE_IN = 'IN';")
            .contains("self::TAX_COUNTRY_CODE_BR,")
            .contains("self::TAX_COUNTRY_CODE_IN,")
    }

    @Test
    fun `falls back to discriminator mapping when a variant has no enum`(@TempDir tempDir: Path) {
        val php = generateWrapper(
            tempDir,
            discriminator = "kind",
            mapping = mapOf("alpha" to "Alpha", "beta" to "Beta"),
            variants = listOf("Alpha" to null, "Beta" to listOf("beta"))
        )

        assertThat(php)
            .contains("const KIND_ALPHA = 'alpha';")
            .contains("const KIND_BETA = 'beta';")
            .contains("function getKindAllowableValues()")
    }

    @Test
    fun `mapping fallback works regardless of variant order`(@TempDir tempDir: Path) {
        // Plain-string variant comes last, so OpenAPI Generator initially drops isEnum on the wrapper
        val php = generateWrapper(
            tempDir,
            discriminator = "taxCountryCode",
            mapping = mapOf("BR" to "BrTax", "IN" to "InTax"),
            variants = listOf("BrTax" to listOf("BR"), "InTax" to null)
        )

        assertThat(php)
            .contains("const TAX_COUNTRY_CODE_BR = 'BR';")
            .contains("const TAX_COUNTRY_CODE_IN = 'IN';")
            .contains("function getTaxCountryCodeAllowableValues()")
            .contains("self::TAX_COUNTRY_CODE_BR,")
            .contains("self::TAX_COUNTRY_CODE_IN,")
    }

    @Test
    fun `does not add extra mapping aliases when variants define enums`(@TempDir tempDir: Path) {
        val php = generateWrapper(
            tempDir,
            discriminator = "type",
            mapping = mapOf("scheme" to "Card", "legacyAlias" to "Card", "applepay" to "ApplePay"),
            variants = listOf("Card" to listOf("scheme"), "ApplePay" to listOf("applepay"))
        )

        assertThat(php)
            .contains("const TYPE_SCHEME = 'scheme';")
            .contains("const TYPE_APPLEPAY = 'applepay';")
            .doesNotContain("LEGACY_ALIAS")
    }
}

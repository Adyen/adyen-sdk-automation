package com.adyen.sdk

import groovy.json.JsonOutput
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
    private fun generateWithDumpTemplate(outputDir: Path, schemas: Map<String, Any>): Path {
        val templateDir = Files.createDirectories(outputDir.resolve("templates"))
        Files.writeString(
            templateDir.resolve("model.mustache"),
            """
            {{#models}}{{#model}}class={{classname}}
            isInterface={{#vendorExtensions.x-adyen-oneof-interface}}true{{/vendorExtensions.x-adyen-oneof-interface}}
            wrapper={{vendorExtensions.x-adyen-oneof-wrapper}}
            implements={{#vendorExtensions.x-adyen-oneof-interfaces}}{{.}};{{/vendorExtensions.x-adyen-oneof-interfaces}}
            {{#vars}}
            var {{name}} type={{{dataType}}} doc={{{vendorExtensions.x-adyen-doc-type}}}
            enum {{name}}={{#isEnum}}{{#allowableValues}}{{#values}}{{.}};{{/values}}{{/allowableValues}}{{/isEnum}}
            {{/vars}}
            {{/model}}{{/models}}
            """.trimIndent()
        )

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
            setOutputDir(outputDir.resolve("out").toString())
            setTemplateDir(templateDir.toString())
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

        return outputDir.resolve("out/lib/Model/Test")
    }

    private fun ref(name: String) = mapOf("\$ref" to "#/components/schemas/$name")

    private fun variant(vararg kinds: String) = mapOf(
        "type" to "object",
        "properties" to mapOf("kind" to mapOf("type" to "string", "enum" to kinds.toList()))
    )

    private fun wrapper(variants: List<String>, mapping: Map<String, String>) = mapOf(
        "discriminator" to mapOf(
            "propertyName" to "kind",
            "mapping" to mapping.mapValues { "#/components/schemas/${it.value}" }
        ),
        "oneOf" to variants.map { ref(it) }
    )

    private fun oneOfInterfaceSchemas(): LinkedHashMap<String, Any> = linkedMapOf(
        "Alpha" to variant("alpha"),
        "Beta" to variant("beta"),
        "Gamma" to variant("gamma"),
        // Gamma is reachable only through the discriminator mapping, not through oneOf
        "Pet" to wrapper(listOf("Alpha", "Beta"), mapOf("alpha" to "Alpha", "beta" to "Beta", "gamma" to "Gamma")),
        "Toy" to wrapper(listOf("Beta"), mapOf("beta" to "Beta")),
        "Animal" to mapOf(
            "type" to "object",
            "required" to listOf("animalType"),
            "properties" to mapOf("animalType" to mapOf("type" to "string")),
            "discriminator" to mapOf(
                "propertyName" to "animalType",
                "mapping" to mapOf("dog" to "#/components/schemas/Dog")
            )
        ),
        "Dog" to mapOf(
            "allOf" to listOf(
                ref("Animal"),
                mapOf("type" to "object", "properties" to mapOf("bark" to mapOf("type" to "boolean")))
            )
        ),
        "Owner" to mapOf(
            "type" to "object",
            "properties" to mapOf(
                "pet" to ref("Pet"),
                "pets" to mapOf("type" to "array", "items" to ref("Pet")),
                "toy" to ref("Toy"),
                "animal" to ref("Animal"),
                "name" to mapOf("type" to "string")
            )
        )
    )

    @Test
    fun `generates a marker interface per oneOf wrapper`(@TempDir tempDir: Path) {
        val models = generateWithDumpTemplate(tempDir, oneOfInterfaceSchemas())

        assertThat(Files.readString(models.resolve("PetInterface.php")))
            .contains("class=PetInterface\n")
            .contains("isInterface=true\n")
            .contains("wrapper=Pet\n")
        assertThat(Files.readString(models.resolve("ToyInterface.php")))
            .contains("wrapper=Toy\n")
        assertThat(Files.readString(models.resolve("Pet.php"))).contains("isInterface=\n")
    }

    @Test
    fun `wrappers and variants implement every interface they belong to`(@TempDir tempDir: Path) {
        val models = generateWithDumpTemplate(tempDir, oneOfInterfaceSchemas())

        assertThat(Files.readString(models.resolve("Pet.php"))).contains("implements=PetInterface;\n")
        assertThat(Files.readString(models.resolve("Alpha.php"))).contains("implements=PetInterface;\n")
        assertThat(Files.readString(models.resolve("Beta.php"))).contains("implements=PetInterface;ToyInterface;\n")
        assertThat(Files.readString(models.resolve("Gamma.php"))).contains("implements=PetInterface;\n")
        assertThat(Files.readString(models.resolve("Owner.php"))).contains("implements=\n")
    }

    @Test
    fun `property docblock types use the interface while openAPITypes keep the wrapper`(@TempDir tempDir: Path) {
        val owner = Files.readString(generateWithDumpTemplate(tempDir, oneOfInterfaceSchemas()).resolve("Owner.php"))

        assertThat(owner)
            .contains("var pet type=\\Adyen\\Model\\Test\\Pet doc=\\Adyen\\Model\\Test\\PetInterface\n")
            .contains("var pets type=\\Adyen\\Model\\Test\\Pet[] doc=\\Adyen\\Model\\Test\\PetInterface[]\n")
            .contains("var toy type=\\Adyen\\Model\\Test\\Toy doc=\\Adyen\\Model\\Test\\ToyInterface\n")
            .contains("var animal type=\\Adyen\\Model\\Test\\Animal doc=\n")
            .contains("var name type=string doc=\n")
    }

    @Test
    fun `allOf inheritance with a discriminator gets no interface`(@TempDir tempDir: Path) {
        val models = generateWithDumpTemplate(tempDir, oneOfInterfaceSchemas())

        assertThat(models.resolve("AnimalInterface.php")).doesNotExist()
        assertThat(Files.readString(models.resolve("Animal.php"))).contains("implements=\n")
        assertThat(Files.readString(models.resolve("Dog.php"))).contains("implements=\n")
    }

    @Test
    fun `fails when a schema already uses the interface name`(@TempDir tempDir: Path) {
        val schemas = oneOfInterfaceSchemas().apply { put("PetInterface", variant("other")) }

        assertThatThrownBy { generateWithDumpTemplate(tempDir, schemas) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Cannot generate oneOf interface PetInterface")
    }
    private fun stringProp(vararg values: String): Map<String, Any> =
        if (values.isEmpty()) mapOf("type" to "string") else mapOf("type" to "string", "enum" to values.toList())

    private fun objectSchema(required: List<String>, properties: Map<String, Any>) =
        mapOf("type" to "object", "required" to required, "properties" to properties)

    private fun trackingSchemas(): LinkedHashMap<String, Any> = linkedMapOf(
        "Confirmation" to objectSchema(
            listOf("type", "status"),
            mapOf("type" to stringProp("confirmation"), "status" to stringProp("credited", "accepted"))
        ),
        "Estimation" to objectSchema(
            listOf("type", "estimatedArrivalTime"),
            mapOf("type" to stringProp("estimation"), "estimatedArrivalTime" to stringProp())
        ),
        "InternalReview" to objectSchema(
            listOf("type", "status"),
            mapOf(
                "type" to stringProp("internalReview"),
                "status" to stringProp("pending", "failed"),
                "reason" to stringProp("refusedForRegulatoryReasons")
            )
        ),
        "Tracking" to mapOf(
            "discriminator" to mapOf(
                "propertyName" to "type",
                "mapping" to mapOf(
                    "confirmation" to "#/components/schemas/Confirmation",
                    "estimation" to "#/components/schemas/Estimation",
                    "internalReview" to "#/components/schemas/InternalReview"
                )
            ),
            "oneOf" to listOf(ref("Confirmation"), ref("Estimation"), ref("InternalReview"))
        )
    )

    @Test
    fun `shared enum properties merge the values of every variant`(@TempDir tempDir: Path) {
        val tracking = Files.readString(generateWithDumpTemplate(tempDir, trackingSchemas()).resolve("Tracking.php"))

        assertThat(tracking)
            .contains("enum status=pending;failed;credited;accepted;\n")
            .contains("enum type=confirmation;estimation;internalReview;\n")
            .contains("enum estimatedArrivalTime=\n")
    }

    @Test
    fun `a property declared by a single variant keeps its own values`(@TempDir tempDir: Path) {
        val tracking = Files.readString(generateWithDumpTemplate(tempDir, trackingSchemas()).resolve("Tracking.php"))

        assertThat(tracking).contains("enum reason=refusedForRegulatoryReasons;\n")
    }

    private fun paymentMethodSchemas(variantOrder: List<String>): LinkedHashMap<String, Any> {
        val schemas = linkedMapOf<String, Any>(
            "ApplePay" to objectSchema(
                listOf("type"),
                mapOf("type" to stringProp("applepay"), "subtype" to stringProp("express", "sdk"))
            ),
            "Twint" to objectSchema(
                listOf("type"),
                mapOf("type" to stringProp("twint"), "subtype" to stringProp())
            )
        )
        schemas["PaymentMethod"] = mapOf("oneOf" to variantOrder.map { ref(it) })
        return schemas
    }

    @Test
    fun `a shared property stays a plain string when any variant leaves it free-form`(@TempDir tempDir: Path) {
        listOf(listOf("Twint", "ApplePay"), listOf("ApplePay", "Twint")).forEachIndexed { index, order ->
            val models = generateWithDumpTemplate(tempDir.resolve("run$index"), paymentMethodSchemas(order))

            assertThat(Files.readString(models.resolve("PaymentMethod.php")))
                .describedAs("variant order $order")
                .contains("enum subtype=\n")
            assertThat(Files.readString(models.resolve("ApplePay.php")))
                .describedAs("variant order $order")
                .contains("enum subtype=express;sdk;\n")
        }
    }
}

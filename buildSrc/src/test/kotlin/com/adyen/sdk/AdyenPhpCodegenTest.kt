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

    private fun generateWithDumpTemplate(outputDir: Path, schemas: Map<String, Any>): Path {
        val templateDir = Files.createDirectories(outputDir.resolve("templates"))
        Files.writeString(
            templateDir.resolve("model.mustache"),
            """
            {{#models}}{{#model}}class={{classname}}
            isInterface={{#discriminator}}{{#oneOf}}{{#-first}}true{{/-first}}{{/oneOf}}{{/discriminator}}
            implements={{#vendorExtensions.x-implements}}{{.}};{{/vendorExtensions.x-implements}}
            {{#vars}}
            var {{name}} type={{{dataType}}} returnType={{#vendorExtensions.x-return-type}}{{{.}}}{{/vendorExtensions.x-return-type}}{{^vendorExtensions.x-return-type}}{{{dataType}}}{{/vendorExtensions.x-return-type}}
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

    private fun union(variants: List<String>, mapping: Map<String, String>) = mapOf(
        "discriminator" to mapOf(
            "propertyName" to "kind",
            "mapping" to mapping.mapValues { "#/components/schemas/${it.value}" }
        ),
        "oneOf" to variants.map { ref(it) }
    )

    private fun schemas(): LinkedHashMap<String, Any> = linkedMapOf(
        "Alpha" to variant("alpha"),
        "Beta" to variant("beta"),
        "Gamma" to variant("gamma"),
        // Gamma is reachable only through the discriminator mapping, not through oneOf
        "Pet" to union(listOf("Alpha", "Beta"), mapOf("alpha" to "Alpha", "beta" to "Beta", "gamma" to "Gamma")),
        "Toy" to union(listOf("Beta"), mapOf("beta" to "Beta")),
        "UndiscriminatedUnion" to mapOf("oneOf" to listOf(ref("Alpha"), ref("Beta"))),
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
    fun `discriminated oneOf models render in place without extra interface files`(@TempDir tempDir: Path) {
        val models = generateWithDumpTemplate(tempDir, schemas())

        assertThat(models.resolve("PetInterface.php")).doesNotExist()
        assertThat(models.resolve("ToyInterface.php")).doesNotExist()
        assertThat(Files.readString(models.resolve("Pet.php")))
            .contains("isInterface=true\n")
            .contains("implements=\n")
        assertThat(Files.readString(models.resolve("Toy.php")))
            .contains("isInterface=true\n")
            .contains("implements=\n")
        assertThat(Files.readString(models.resolve("Owner.php")))
            .contains("var pet type=\\Adyen\\Model\\Test\\Pet returnType=\\Adyen\\Model\\Test\\Pet|array\n")
            .contains("var pets type=\\Adyen\\Model\\Test\\Pet[] returnType=(\\Adyen\\Model\\Test\\Pet|array)[]\n")
            .contains("var toy type=\\Adyen\\Model\\Test\\Toy returnType=\\Adyen\\Model\\Test\\Toy|array\n")
            .contains("var animal type=\\Adyen\\Model\\Test\\Animal returnType=\\Adyen\\Model\\Test\\Animal\n")
            .contains("var name type=string returnType=string\n")
    }

    @Test
    fun `variants implement every discriminated oneOf union they belong to`(@TempDir tempDir: Path) {
        val models = generateWithDumpTemplate(tempDir, schemas())

        assertThat(Files.readString(models.resolve("Alpha.php"))).contains("implements=Pet;\n")
        assertThat(Files.readString(models.resolve("Beta.php"))).contains("implements=Pet;Toy;\n")
        assertThat(Files.readString(models.resolve("Gamma.php"))).contains("implements=Pet;\n")
        assertThat(Files.readString(models.resolve("Owner.php"))).contains("implements=\n")
    }

    @Test
    fun `allOf inheritance and undiscriminated oneOf do not become interfaces`(@TempDir tempDir: Path) {
        val models = generateWithDumpTemplate(tempDir, schemas())

        assertThat(Files.readString(models.resolve("Animal.php")))
            .contains("isInterface=\n")
            .contains("implements=\n")
        assertThat(Files.readString(models.resolve("Dog.php")))
            .contains("isInterface=\n")
            .contains("implements=\n")
        assertThat(Files.readString(models.resolve("UndiscriminatedUnion.php")))
            .contains("isInterface=\n")
            .contains("implements=\n")
    }

    @Test
    fun `preserves and deduplicates pre-existing x-implements entries`(@TempDir tempDir: Path) {
        val customSchemas = linkedMapOf<String, Any>(
            "Alpha" to (variant("alpha") + ("x-implements" to listOf("CustomInterface", "Pet"))),
            "Beta" to (variant("beta") + ("x-implements" to "SingleInterface")),
            "Pet" to union(listOf("Alpha", "Beta"), mapOf("alpha" to "Alpha", "beta" to "Beta")),
            "Toy" to union(listOf("Beta"), mapOf("beta" to "Beta"))
        )

        val models = generateWithDumpTemplate(tempDir, customSchemas)

        assertThat(Files.readString(models.resolve("Alpha.php")))
            .contains("implements=CustomInterface;Pet;\n")
        assertThat(Files.readString(models.resolve("Beta.php")))
            .contains("implements=SingleInterface;Pet;Toy;\n")
    }
}

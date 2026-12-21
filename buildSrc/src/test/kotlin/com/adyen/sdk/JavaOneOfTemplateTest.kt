package com.adyen.sdk

import groovy.json.JsonOutput
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.openapitools.codegen.DefaultGenerator
import org.openapitools.codegen.config.CodegenConfigurator
import org.openapitools.codegen.config.GlobalSettings
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Renders the Java library's jersey3 oneOf template. The templates live in the Java repository, so the
 * test reads them from the clone used for generation (java/repo/templates-v7) or from -PjavaTemplateDir.
 */
class JavaOneOfTemplateTest {

    private val templateDir: Path =
        Paths.get(System.getProperty("javaTemplateDir") ?: "../java/repo/templates-v7").toAbsolutePath().normalize()

    private fun member(discriminator: String, values: List<String>) = mapOf(
        "type" to "object",
        "properties" to mapOf(
            discriminator to mapOf("type" to "string", "enum" to values),
            "city" to mapOf("type" to "string")
        ),
        "required" to listOf(discriminator)
    )

    private fun ref(name: String) = mapOf("\$ref" to "#/components/schemas/$name")

    private fun generate(outputDir: Path, schemas: Map<String, Any>, model: String): String {
        assumeTrue(
            Files.isRegularFile(templateDir.resolve("libraries/jersey3/oneof_model.mustache")),
            "Java templates not found at $templateDir; clone the Java repo or pass -PjavaTemplateDir"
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

        // Mirrors the Java project configuration in java/build.gradle.kts.
        val configurator = CodegenConfigurator().apply {
            setGeneratorName("java")
            setLibrary("jersey3")
            setTemplateDir(templateDir.toString())
            setInputSpec(specFile.toString())
            setOutputDir(outputDir.toString())
            setModelPackage("com.adyen.model.test")
            setApiPackage("com.adyen.service.test")
            setValidateSpec(false)
            addAdditionalProperty("dateLibrary", "java8")
            addAdditionalProperty("openApiNullable", "false")
            addAdditionalProperty("enumPropertyNaming", "legacy")
            addAdditionalProperty("javaxPackage", "jakarta")
            addAdditionalProperty("containerDefaultToNull", "true")
            addGlobalProperty("models", "")
            addGlobalProperty("modelDocs", "false")
            addGlobalProperty("modelTests", "false")
        }

        try {
            DefaultGenerator(false).opts(configurator.toClientOptInput()).generate()
        } finally {
            GlobalSettings.reset()
        }

        return Files.readString(outputDir.resolve("src/main/java/com/adyen/model/test/$model.java"))
    }

    @Test
    fun `matches oneOf members on a discriminator not named type`(@TempDir tempDir: Path) {
        // Same shape as Management v3 LocalizedInformation.localizedAddress
        val java = generate(
            tempDir,
            linkedMapOf(
                "LocalizedInformation" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "localizedAddress" to mapOf(
                            "type" to "array",
                            "items" to mapOf(
                                "oneOf" to listOf(ref("JapaneseLocalizedAddress")),
                                "discriminator" to mapOf(
                                    "propertyName" to "script",
                                    "mapping" to mapOf(
                                        "ja-Kana" to "#/components/schemas/JapaneseLocalizedAddress",
                                        "ja-Hani" to "#/components/schemas/JapaneseLocalizedAddress"
                                    )
                                )
                            )
                        )
                    )
                ),
                "JapaneseLocalizedAddress" to member("script", listOf("ja-Kana", "ja-Hani"))
            ),
            "LocalizedInformationLocalizedAddressInner"
        )

        assertThat(java)
            .contains("tree.findValue(\"script\")")
            .contains("JapaneseLocalizedAddress.ScriptEnum.values()")
            .doesNotContain("tree.findValue(\"type\")")
            .doesNotContain(".TypeEnum.values()")
    }

    @Test
    fun `keeps matching on type when the discriminator is type`(@TempDir tempDir: Path) {
        // Same shape as Management v3 ScheduleTerminalActionsRequest.actionDetails
        val java = generate(
            tempDir,
            linkedMapOf(
                "ActionDetails" to mapOf(
                    "oneOf" to listOf(ref("ForceRebootDetails"), ref("UninstallAndroidAppDetails")),
                    "discriminator" to mapOf(
                        "propertyName" to "type",
                        "mapping" to mapOf(
                            "ForceReboot" to "#/components/schemas/ForceRebootDetails",
                            "UninstallAndroidApp" to "#/components/schemas/UninstallAndroidAppDetails"
                        )
                    )
                ),
                "ForceRebootDetails" to member("type", listOf("ForceReboot")),
                "UninstallAndroidAppDetails" to member("type", listOf("UninstallAndroidApp"))
            ),
            "ActionDetails"
        )

        assertThat(java)
            .contains("tree.findValue(\"type\")")
            .contains("ForceRebootDetails.TypeEnum.values()")
            .contains("UninstallAndroidAppDetails.TypeEnum.values()")
    }

    @Test
    fun `falls back to type when the oneOf has no discriminator`(@TempDir tempDir: Path) {
        val java = generate(
            tempDir,
            linkedMapOf(
                "PaymentDetails" to mapOf(
                    "oneOf" to listOf(ref("CardDetails"), ref("IdealDetails"))
                ),
                "CardDetails" to member("type", listOf("scheme")),
                "IdealDetails" to member("type", listOf("ideal"))
            ),
            "PaymentDetails"
        )

        assertThat(java)
            .contains("tree.findValue(\"type\")")
            .contains("CardDetails.TypeEnum.values()")
            .contains("IdealDetails.TypeEnum.values()")
    }
}

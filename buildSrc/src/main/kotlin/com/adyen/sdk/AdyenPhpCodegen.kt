package com.adyen.sdk

import groovy.json.JsonSlurper
import org.openapitools.codegen.CodegenModel
import org.openapitools.codegen.CodegenProperty
import org.openapitools.codegen.languages.PhpClientCodegen
import org.openapitools.codegen.model.ModelMap
import org.openapitools.codegen.model.ModelsMap
import org.openapitools.codegen.model.OperationsMap
import java.io.File

/**
 * Custom PHP generator used by the PHP Gradle tasks (`com.adyen.sdk.AdyenPhpCodegen`).
 *
 * OpenAPI Generator flattens `oneOf` models into a single PHP class. When variants
 * share a discriminator property (like `taxCountryCode` or `script`), the last variant
 * overwrites the earlier enum values. This merges all variant values back together, for the
 * discriminator and for other properties the variants share.
 *
 * It also generates a marker interface per `oneOf` wrapper, and lets webhook handlers
 * recognise webhook payloads that have no `type` attribute.
 */
class AdyenPhpCodegen : PhpClientCodegen() {

    override fun postProcessAllModels(objs: MutableMap<String, ModelsMap>): MutableMap<String, ModelsMap> {
        val result = super.postProcessAllModels(objs)

        val modelsByName = result.values
            .flatMap { it.models.orEmpty() }
            .map { it.model }
            .associateBy { it.classname }

        mergeDiscriminatorEnums(modelsByName)
        mergeSharedVariantEnums(modelsByName)
        addOneOfInterfaces(result, modelsByName)
        addUntypedWebhookRoots(modelsByName)

        return result
    }

    override fun postProcessOperationsWithModels(objs: OperationsMap, allModels: List<ModelMap>): OperationsMap {
        val result = super.postProcessOperationsWithModels(objs, allModels)

        // The service-level host index only selects between operation-level servers; the
        // API-level servers are chosen by environment and region instead.
        if (result.operations?.operation.orEmpty().any { !it.servers.isNullOrEmpty() }) {
            result[AP_HAS_OPERATION_SERVERS] = true
        }

        return result
    }

    private fun mergeDiscriminatorEnums(modelsByName: Map<String, CodegenModel>) {
        modelsByName.values.forEach { model ->
            val discriminator = model.discriminator ?: return@forEach
            if (model.oneOf.isEmpty()) return@forEach

            val discPropName = discriminator.propertyBaseName ?: return@forEach
            val discProps = (model.vars.orEmpty() + model.allVars.orEmpty())
                .filter { it.baseName == discPropName }
            if (discProps.isEmpty()) return@forEach

            val merged = LinkedHashSet<Any>()
            model.oneOf.forEach { childName ->
                val childModel = modelsByName[childName]
                val childProp = (childModel?.vars.orEmpty() + childModel?.allVars.orEmpty())
                    .firstOrNull { it.baseName == discPropName }
                val childValues = childProp?.allowableValues?.get("values") as? Collection<*>
                if (!childValues.isNullOrEmpty()) {
                    merged.addAll(childValues.filterNotNull())
                } else {
                    // Fall back to the discriminator mapping if this variant has no inline enum
                    discriminator.mappedModels
                        ?.filter { it.modelName == childName }
                        ?.mapNotNull { it.mappingName }
                        ?.forEach { merged.add(it) }
                }
            }

            if (merged.isEmpty()) return@forEach

            discProps.forEach { prop ->
                if (mergeEnumValues(prop, merged)) {
                    model.hasEnums = true
                }
            }
        }
    }

    /**
     * The deserializer returns the concrete variant selected by the discriminator, or the
     * wrapper itself when the value is unknown or missing. Variants are shared between
     * wrappers, so a common parent class is impossible; instead every wrapper gets a marker
     * interface that the wrapper and its variants implement, and docblocks use that interface.
     * `dataType` stays on the wrapper because the serializer reads its DISCRIMINATOR_MAPPING.
     */
    private fun addOneOfInterfaces(
        result: MutableMap<String, ModelsMap>,
        modelsByName: Map<String, CodegenModel>
    ) {
        val wrappers = modelsByName.values
            .filter { it.discriminator != null && it.oneOf.isNotEmpty() }
            .sortedBy { it.classname }
        if (wrappers.isEmpty()) return

        val interfacesByModel = mutableMapOf<String, MutableSet<String>>()
        val interfaceByWrapper = linkedMapOf<String, String>()

        wrappers.forEach { wrapper ->
            val interfaceName = wrapper.classname + ONE_OF_INTERFACE_SUFFIX
            check(!modelsByName.containsKey(interfaceName) && !result.containsKey(interfaceName)) {
                "Cannot generate oneOf interface $interfaceName: a model with that name already exists"
            }
            interfaceByWrapper[wrapper.classname] = interfaceName

            // DISCRIMINATOR_MAPPING decides what the serializer instantiates, so its targets must
            // implement the interface even when they are not listed in oneOf.
            val mappedVariants = wrapper.discriminator.mappedModels.orEmpty().mapNotNull { it.modelName }
            val variants = (wrapper.oneOf + mappedVariants)
                .filter { it != wrapper.classname && modelsByName.containsKey(it) }
                .distinct()
                .sorted()
            (listOf(wrapper.classname) + variants).forEach {
                interfacesByModel.getOrPut(it) { sortedSetOf() }.add(interfaceName)
            }

            val wrapperModels = result.values.first { map -> map.models.orEmpty().any { it.model === wrapper } }
            val interfaceModel = CodegenModel().apply {
                name = interfaceName
                classname = interfaceName
                vendorExtensions[VE_IS_INTERFACE] = true
                vendorExtensions[VE_WRAPPER] = wrapper.classname
                vendorExtensions[VE_DISCRIMINATOR] =
                    wrapper.discriminator.propertyBaseName ?: wrapper.discriminator.propertyName
                vendorExtensions[VE_VARIANTS] = variants
            }
            result[interfaceName] = ModelsMap().apply {
                putAll(wrapperModels.filterKeys { it != "models" })
                setModels(listOf(ModelMap().apply { setModel(interfaceModel) }))
            }
        }

        interfacesByModel.forEach { (className, interfaces) ->
            val model = modelsByName.getValue(className)
            model.vendorExtensions[VE_HAS_INTERFACES] = true
            model.vendorExtensions[VE_INTERFACES] = interfaces.toList()
        }

        val wrapperReference = Regex(
            "(?<=\\\\)(" + interfaceByWrapper.keys.joinToString("|") { Regex.escape(it) } + ")(?![A-Za-z0-9_])"
        )
        modelsByName.values.forEach { model ->
            listOf(
                model.vars.orEmpty(), model.allVars.orEmpty(), model.requiredVars.orEmpty(),
                model.optionalVars.orEmpty(), model.readOnlyVars.orEmpty(), model.readWriteVars.orEmpty()
            ).flatten().forEach { prop ->
                val dataType = prop.dataType ?: return@forEach
                val docType = wrapperReference.replace(dataType) { interfaceByWrapper.getValue(it.value) }
                if (docType != dataType) prop.vendorExtensions[VE_DOC_TYPE] = docType
            }
        }
    }

    /**
     * Webhook handlers identify a payload by its `type` attribute, but some payloads, like
     * `terminalAssignment.completed`, have none. Those are matched by their required fields
     * instead. The payload schemas are listed under `webhooks`, which the parser drops for
     * OpenAPI 3.0 documents, so they are read from the spec file.
     */
    private fun addUntypedWebhookRoots(modelsByName: Map<String, CodegenModel>) {
        val roots = webhookPayloadSchemaNames()
            .mapNotNull { modelsByName[toModelName(it)] }
            .filter { model ->
                model.vendorExtensions[VE_WEBHOOK_ROOT] != true && model.vars.orEmpty().none { it.baseName == "type" }
            }
            .distinctBy { it.classname }
            .sortedBy { it.classname }
            .map { model ->
                val requiredFields = model.requiredVars.orEmpty().map { it.baseName }.distinct().sorted()
                check(requiredFields.isNotEmpty()) {
                    "Webhook payload ${model.classname} has no `type` attribute and no required fields to identify it"
                }
                model.vendorExtensions[VE_UNTYPED_WEBHOOK_ROOT] = true
                mapOf("className" to model.classname, "requiredFields" to requiredFields)
            }

        if (roots.isNotEmpty()) {
            additionalProperties[AP_HAS_UNTYPED_WEBHOOK_ROOTS] = true
            additionalProperties[AP_UNTYPED_WEBHOOK_ROOTS] = roots
        }
    }

    private fun webhookPayloadSchemaNames(): List<String> {
        val specFile = inputSpec?.let(::File)?.takeIf { it.isFile } ?: return emptyList()
        val spec = runCatching { JsonSlurper().parse(specFile) as? Map<*, *> }.getOrNull() ?: return emptyList()
        val webhooks = spec["webhooks"] as? Map<*, *> ?: return emptyList()

        return webhooks.values
            .flatMap { pathItem -> (pathItem as? Map<*, *>)?.values.orEmpty() }
            .flatMap { operation ->
                val content = ((operation as? Map<*, *>)?.get("requestBody") as? Map<*, *>)?.get("content") as? Map<*, *>
                content?.values.orEmpty()
            }
            .mapNotNull { media -> ((media as? Map<*, *>)?.get("schema") as? Map<*, *>)?.get("\$ref") as? String }
            .map { it.substringAfterLast('/') }
            .distinct()
    }

    /**
     * OpenAPI Generator flattens all variants of a `oneOf` into the wrapper, so a property that
     * several variants share takes the definition of whichever variant came last. A shared
     * property becomes an enum of all their values only when every variant declaring it is
     * an enum; when any of them is a free-form string, it stays a plain string.
     */
    private fun mergeSharedVariantEnums(modelsByName: Map<String, CodegenModel>) {
        modelsByName.values.filter { it.oneOf.isNotEmpty() }.forEach { wrapper ->
            val mappedVariants = wrapper.discriminator?.mappedModels.orEmpty().mapNotNull { it.modelName }
            val variants = (wrapper.oneOf + mappedVariants)
                .filter { it != wrapper.classname }
                .distinct()
                .mapNotNull { modelsByName[it] }
            val discriminatorName = wrapper.discriminator?.propertyBaseName

            wrapper.vars.orEmpty().map { it.baseName }.distinct().filter { it != discriminatorName }.forEach { name ->
                val wrapperProps = propertiesNamed(wrapper, name)
                val declaring = variants.mapNotNull { variant -> propertiesNamed(variant, name).firstOrNull() }
                if (declaring.isEmpty() || (wrapperProps + declaring).any { it.isContainer }) return@forEach

                if (declaring.all { it.isEnum && !enumValues(it).isNullOrEmpty() }) {
                    val merged = LinkedHashSet<Any>()
                    declaring.forEach { merged.addAll(enumValues(it).orEmpty()) }
                    wrapperProps.forEach { mergeEnumValues(it, merged) }
                } else if (declaring.any { it.isString && !it.isEnum && !it.isEnumRef }) {
                    wrapperProps.filter { it.isEnum }.forEach(::clearEnum)
                }
            }

            wrapper.hasEnums = wrapper.vars.any { it.isEnum }
        }
    }

    private fun propertiesNamed(model: CodegenModel, baseName: String): List<CodegenProperty> =
        listOf(
            model.vars.orEmpty(), model.allVars.orEmpty(), model.requiredVars.orEmpty(),
            model.optionalVars.orEmpty(), model.readOnlyVars.orEmpty(), model.readWriteVars.orEmpty()
        ).flatten().filter { it.baseName == baseName }.distinctBy { System.identityHashCode(it) }

    private fun enumValues(prop: CodegenProperty): List<Any>? =
        (prop.allowableValues?.get("values") as? Collection<*>)?.filterNotNull()

    private fun clearEnum(prop: CodegenProperty) {
        prop.isEnum = false
        prop._enum = null
        prop.allowableValues = null
        prop.enumName = null
        prop.datatypeWithEnum = prop.dataType
    }

    private fun mergeEnumValues(prop: CodegenProperty, merged: LinkedHashSet<Any>): Boolean {
        val existing = (prop.allowableValues?.get("values") as? Collection<*>)
            ?.filterNotNull()
            .orEmpty()

        // Skip if nothing is missing so already-complete models keep their exact order
        if (prop.isEnum && existing.toSet() == merged) return false

        val combined = LinkedHashSet<Any>().apply {
            addAll(existing)
            addAll(merged)
        }

        prop.isEnum = true
        if (prop.enumName.isNullOrBlank()) {
            prop.enumName = toEnumName(prop)
        }
        val allowable = prop.allowableValues?.toMutableMap() ?: HashMap()
        allowable["values"] = combined.toList()
        allowable.remove("enumVars")
        prop.allowableValues = allowable
        updateCodegenPropertyEnum(prop)
        return true
    }

    private companion object {
        const val ONE_OF_INTERFACE_SUFFIX = "Interface"
        const val VE_IS_INTERFACE = "x-adyen-oneof-interface"
        const val VE_WRAPPER = "x-adyen-oneof-wrapper"
        const val VE_DISCRIMINATOR = "x-adyen-oneof-discriminator"
        const val VE_VARIANTS = "x-adyen-oneof-variants"
        const val VE_HAS_INTERFACES = "x-adyen-has-oneof-interfaces"
        const val VE_INTERFACES = "x-adyen-oneof-interfaces"
        const val VE_DOC_TYPE = "x-adyen-doc-type"
        const val VE_WEBHOOK_ROOT = "x-webhook-root"
        const val VE_UNTYPED_WEBHOOK_ROOT = "x-adyen-untyped-webhook-root"
        const val AP_HAS_UNTYPED_WEBHOOK_ROOTS = "adyenHasUntypedWebhookRoots"
        const val AP_UNTYPED_WEBHOOK_ROOTS = "adyenUntypedWebhookRoots"
        const val AP_HAS_OPERATION_SERVERS = "adyenHasOperationServers"
    }
}

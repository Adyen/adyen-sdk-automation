package com.adyen.sdk

import org.openapitools.codegen.CodegenModel
import org.openapitools.codegen.CodegenProperty
import org.openapitools.codegen.languages.PhpClientCodegen
import org.openapitools.codegen.model.ModelMap
import org.openapitools.codegen.model.ModelsMap

/**
 * Custom PHP generator used by the PHP Gradle tasks (`com.adyen.sdk.AdyenPhpCodegen`).
 *
 * OpenAPI Generator flattens `oneOf` models into a single PHP class. When variants
 * share a discriminator property (like `taxCountryCode` or `script`), the last variant
 * overwrites the earlier enum values. This merges all variant values back together, for the
 * discriminator and for other properties the variants share.
 *
 * It also generates a marker interface per `oneOf` wrapper, so docblocks can name a type
 * that covers both the wrapper and the variants the deserializer returns.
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
            (listOf(wrapper.classname) + wrapper.oneOf + mappedVariants)
                .filter { modelsByName.containsKey(it) }
                .forEach { interfacesByModel.getOrPut(it) { sortedSetOf() }.add(interfaceName) }

            val wrapperModels = result.values.first { map -> map.models.orEmpty().any { it.model === wrapper } }
            val interfaceModel = CodegenModel().apply {
                name = interfaceName
                classname = interfaceName
                vendorExtensions[VE_IS_INTERFACE] = true
                vendorExtensions[VE_WRAPPER] = wrapper.classname
            }
            result[interfaceName] = ModelsMap().apply {
                putAll(wrapperModels.filterKeys { it != "models" })
                setModels(listOf(ModelMap().apply { setModel(interfaceModel) }))
            }
        }

        interfacesByModel.forEach { (className, interfaces) ->
            modelsByName.getValue(className).vendorExtensions[VE_INTERFACES] = interfaces.toList()
        }

        val wrapperReference = Regex(
            "(?<=\\\\)(" + interfaceByWrapper.keys.joinToString("|") { Regex.escape(it) } + ")(?![A-Za-z0-9_])"
        )
        modelsByName.values.forEach { model ->
            allProperties(model).forEach { prop ->
                val dataType = prop.dataType ?: return@forEach
                val docType = wrapperReference.replace(dataType) { interfaceByWrapper.getValue(it.value) }
                if (docType != dataType) prop.vendorExtensions[VE_DOC_TYPE] = docType
            }
        }
    }

    private fun allProperties(model: CodegenModel): List<CodegenProperty> =
        listOf(
            model.vars.orEmpty(), model.allVars.orEmpty(), model.requiredVars.orEmpty(),
            model.optionalVars.orEmpty(), model.readOnlyVars.orEmpty(), model.readWriteVars.orEmpty()
        ).flatten().distinctBy { System.identityHashCode(it) }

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

            wrapper.hasEnums = wrapper.vars.orEmpty().any { it.isEnum }
        }
    }

    private fun propertiesNamed(model: CodegenModel, baseName: String): List<CodegenProperty> =
        allProperties(model).filter { it.baseName == baseName }.distinctBy { System.identityHashCode(it) }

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
        // allowableValues may be shared with the variant property or immutable, so edit a copy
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
        const val VE_INTERFACES = "x-adyen-oneof-interfaces"
        const val VE_DOC_TYPE = "x-adyen-doc-type"
    }
}

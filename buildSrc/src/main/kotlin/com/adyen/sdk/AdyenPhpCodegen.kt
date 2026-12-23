package com.adyen.sdk

import org.openapitools.codegen.CodegenProperty
import org.openapitools.codegen.languages.PhpClientCodegen
import org.openapitools.codegen.model.ModelsMap

/**
 * Custom PHP generator used by the PHP Gradle tasks (`com.adyen.sdk.AdyenPhpCodegen`).
 *
 * OpenAPI Generator flattens `oneOf` models into a single PHP class. When variants
 * share a discriminator property (like `taxCountryCode` or `script`), the last variant
 * overwrites the earlier enum values. This merges all variant values back together.
 */
class AdyenPhpCodegen : PhpClientCodegen() {

    override fun postProcessAllModels(objs: MutableMap<String, ModelsMap>): MutableMap<String, ModelsMap> {
        val result = super.postProcessAllModels(objs)

        val modelsByName = result.values
            .flatMap { it.models.orEmpty() }
            .map { it.model }
            .associateBy { it.classname }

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

        return result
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
        val allowable = prop.allowableValues?.toMutableMap() ?: mutableMapOf()
        allowable["values"] = combined.toList()
        allowable.remove("enumVars")
        prop.allowableValues = allowable
        updateCodegenPropertyEnum(prop)
        return true
    }
}

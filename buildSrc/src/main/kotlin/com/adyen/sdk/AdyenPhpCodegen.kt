package com.adyen.sdk

import org.openapitools.codegen.languages.PhpClientCodegen
import org.openapitools.codegen.model.ModelsMap

/**
 * Custom PHP generator used by the PHP Gradle tasks (`com.adyen.sdk.AdyenPhpCodegen`).
 *
 * Discriminated `oneOf` models are rendered directly as PHP interfaces by the model
 * templates. This records those interface names on each implementing variant via
 * OpenAPI Generator's standard `x-implements` extension, and annotates `oneOf`
 * property getter return types (`x-return-type`) to include `|array` for the
 * unknown-discriminator fallback.
 */
class AdyenPhpCodegen : PhpClientCodegen() {

    override fun postProcessAllModels(objs: MutableMap<String, ModelsMap>): MutableMap<String, ModelsMap> {
        val result = super.postProcessAllModels(objs)
        val modelsByName = result.values
            .flatMap { it.models.orEmpty() }
            .map { it.model }
            .associateBy { it.classname }

        val unionNames = mutableSetOf<String>()
        val interfacesByModel = mutableMapOf<String, MutableSet<String>>()
        modelsByName.values
            .filter { it.discriminator != null && it.oneOf.isNotEmpty() }
            .forEach { union ->
                unionNames.add(union.classname)
                val variants = union.oneOf + union.discriminator.mappedModels.orEmpty().mapNotNull { it.modelName }
                variants
                    .filter { it != union.classname && modelsByName.containsKey(it) }
                    .forEach { interfacesByModel.getOrPut(it) { sortedSetOf() }.add(union.classname) }
            }

        interfacesByModel.forEach { (className, interfaces) ->
            val extensions = modelsByName.getValue(className).vendorExtensions
            val existing = when (val current = extensions["x-implements"]) {
                is Collection<*> -> current.filterIsInstance<String>()
                is String -> listOf(current)
                else -> emptyList()
            }
            extensions["x-implements"] = (existing + interfaces).distinct()
        }

        modelsByName.values.forEach { model ->
            (model.vars + model.allVars).distinct().forEach { prop ->
                val returnType = when {
                    !prop.isContainer && prop.complexType in unionNames -> "${prop.dataType}|array"
                    prop.isArray && prop.items?.complexType in unionNames -> "(${prop.items.dataType}|array)[]"
                    prop.isMap && prop.items?.complexType in unionNames -> "array<string,${prop.items.dataType}|array>"
                    else -> null
                }
                if (returnType != null) {
                    prop.vendorExtensions.putIfAbsent("x-return-type", returnType)
                }
            }
        }

        return result
    }
}

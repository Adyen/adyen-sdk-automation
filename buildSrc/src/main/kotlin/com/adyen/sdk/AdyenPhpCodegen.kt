package com.adyen.sdk

import org.openapitools.codegen.languages.PhpClientCodegen
import org.openapitools.codegen.model.ModelsMap

/**
 * Custom PHP generator used by the PHP Gradle tasks (`com.adyen.sdk.AdyenPhpCodegen`).
 *
 * Discriminated `oneOf` models are rendered directly as PHP interfaces by the model
 * templates. This records those interface names on each implementing variant via
 * OpenAPI Generator's standard `x-implements` extension.
 */
class AdyenPhpCodegen : PhpClientCodegen() {

    override fun postProcessAllModels(objs: MutableMap<String, ModelsMap>): MutableMap<String, ModelsMap> {
        val result = super.postProcessAllModels(objs)
        val modelsByName = result.values
            .flatMap { it.models.orEmpty() }
            .map { it.model }
            .associateBy { it.classname }

        val interfacesByModel = mutableMapOf<String, MutableSet<String>>()
        modelsByName.values
            .filter { it.discriminator != null && it.oneOf.isNotEmpty() }
            .forEach { union ->
                val variants = union.oneOf + union.discriminator.mappedModels.orEmpty().mapNotNull { it.modelName }
                variants
                    .filter { it != union.classname && modelsByName.containsKey(it) }
                    .forEach { interfacesByModel.getOrPut(it) { sortedSetOf() }.add(union.classname) }
            }

        interfacesByModel.forEach { (className, interfaces) ->
            modelsByName.getValue(className).vendorExtensions["x-implements"] = interfaces.toList()
        }

        return result
    }
}

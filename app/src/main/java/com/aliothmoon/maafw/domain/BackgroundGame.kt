package com.aliothmoon.maafw.domain

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Only the explicit StartApp target is used. No login pipeline is executed. */
data class BackgroundGame(val channel: String, val label: String, val component: String) {
    companion object {
        private val spec = Regex("""[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+(?:/\.?[A-Za-z_][A-Za-z0-9_.$]*)?""")
        fun valid(component: String) = component.length <= 512 && spec.matches(component)
    }
}

internal fun ProjectDefinition.backgroundGames(resourceName: String?): List<BackgroundGame> {
    val paths = resources.firstOrNull { it.name == resourceName }?.paths.orEmpty()
    val japanese = when {
        "resource/jp" in paths -> true
        "resource/cn" in paths -> false
        else -> return emptyList()
    }
    val option = options["包名"] as? OptionDefinition.Choice ?: return emptyList()
    return option.cases.mapNotNull { case ->
        if ((case.name == "日服") != japanese) return@mapNotNull null
        val node = case.pipelineOverride["打开游戏"] as? JsonObject ?: return@mapNotNull null
        val action = node["action"] as? JsonObject ?: return@mapNotNull null
        if ((action["type"] as? JsonPrimitive)?.content != "StartApp") return@mapNotNull null
        val params = action["param"] as? JsonObject ?: return@mapNotNull null
        val target = params["package"] as? JsonPrimitive ?: return@mapNotNull null
        if (!target.isString || !BackgroundGame.valid(target.content)) return@mapNotNull null
        BackgroundGame(case.name, case.label, target.content)
    }
}

internal fun List<BackgroundGame>.preferredGame(
    loginChannel: String?,
    defaultChannel: String?,
): BackgroundGame? = firstOrNull { it.channel == loginChannel }
    ?: firstOrNull { it.channel == defaultChannel }
    ?: singleOrNull()

internal enum class BackgroundLaunch(val code: Int) {
    OPENED(0), ALREADY_OPEN(1), BUSY(2), OTHER_DISPLAY(3), OCCUPIED(4),
    MISSING(5), DISPLAY_FAILED(6), LAUNCH_FAILED(7), UNKNOWN_LOCATION(8), NOT_CONFIRMED(9),
}

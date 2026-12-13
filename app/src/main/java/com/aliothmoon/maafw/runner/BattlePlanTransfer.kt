package com.aliothmoon.maafw.runner

import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.project.BattlePlanImport
import com.aliothmoon.maafw.project.BattlePlanImport.Companion.readLimited
import com.aliothmoon.maafw.project.BattlePlanImportException
import com.aliothmoon.maafw.project.MAX_BATTLE_PLAN_BYTES
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.util.Base64
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Binder 的字符串按 UTF-16 传输。整轮预留协议和并发调用空间，另外限制压缩数据总量。
internal const val MAX_BATTLE_RUN_CHARS = 384 * 1024
private const val MAX_PLAN_CHARS = 256 * 1024
private val sourceKeys = setOf("chaldea_import_source", "chaldea_import_source_file")

/** 只遍历本轮生效的 patch，保留原始文件名和顺序，不改用户配置。 */
internal fun collectBattlePlans(piRoot: File, tasks: List<RuntimeTask>): Map<String, String> {
    val sources = mutableSetOf<String>()
    fun visit(node: JsonElement) {
        when (node) {
            is JsonArray -> node.forEach(::visit)
            is JsonObject -> node.forEach { (key, value) ->
                if (key in sourceKeys && value is JsonPrimitive && value.isString) {
                    sources += value.content.trim()
                } else visit(value)
            }
            is JsonPrimitive -> Unit
        }
    }
    tasks.forEach { it.pipelineOverrides.forEach(::visit) }
    val result = mutableMapOf<String, String>()
    var remaining = MAX_PLAN_CHARS
    for (source in sources) {
        val encoded = readBattlePlan(piRoot, source) ?: continue
        remaining -= encoded.length
        if (remaining < 0) throw BattlePlanImportException(R.string.battle_run_too_large)
        result[source] = encoded
    }
    return result
}

/** 只代读 APP 的方案目录。链接、ID、离线串及其他显式路径继续走 Agent 原有解析。 */
private fun readBattlePlan(piRoot: File, source: String): String? {
    if (source.isBlank() || source.all { it.isDigit() } || source.startsWith("?") ||
        source.startsWith("data=") || source.startsWith("id=") || source.contains("://") ||
        ('.' !in source && (source.startsWith("H4s") || source.startsWith("GH4s")))
    ) return null
    val folder = File(piRoot, "config/Battle")
    val name = when {
        source.startsWith("${folder.absolutePath}/") -> source.removePrefix("${folder.absolutePath}/")
        source.startsWith("./config/Battle/") -> source.removePrefix("./config/Battle/")
        else -> source.removePrefix("config/Battle/")
    }
    if (name.isBlank() || '/' in name || '\\' in name || name.startsWith('.') || '\u0000' in name) return null
    val names = if (name.endsWith(".json", ignoreCase = true)) listOf(name) else listOf(name, "$name.json")
    try {
        for (candidate in names) {
            val file = File(folder, candidate)
            if (file.canonicalFile.parentFile != folder.canonicalFile) {
                throw BattlePlanImportException(R.string.battle_run_denied, name)
            }
            val raw = try {
                Files.newInputStream(file.toPath()).use { it.readLimited(MAX_BATTLE_PLAN_BYTES) }
            } catch (_: NoSuchFileException) {
                continue
            }
            val bom = BattlePlanImport.bomLength(raw)
            val bytes = if (bom > 0) raw.copyOfRange(bom, raw.size) else raw
            try {
                BattlePlanImport.parsePlan(bytes)
            } catch (_: BattlePlanImportException) {
                throw BattlePlanImportException(R.string.battle_run_invalid, name)
            }
            val output = ByteArrayOutputStream()
            GZIPOutputStream(output).use { it.write(bytes) }
            return "data=G" + Base64.getUrlEncoder().withoutPadding().encodeToString(output.toByteArray())
        }
        // 同名本地文件优先，内置试炼示例的白名单仍由 Agent 判断。
        if (name == source && names.any { File(piRoot, "resource/base/battle_presets/$it").isFile }) return null
        throw BattlePlanImportException(R.string.battle_run_missing, name)
    } catch (_: AccessDeniedException) {
        throw BattlePlanImportException(R.string.battle_run_denied, name)
    } catch (_: SecurityException) {
        throw BattlePlanImportException(R.string.battle_run_denied, name)
    } catch (_: IOException) {
        throw BattlePlanImportException(R.string.battle_run_read_failed, name)
    }
}

/** 在特权进程内、投递单个任务之前展开，不让 shell 再打开 APP 导入的文件。 */
internal fun JsonElement.withBattlePlans(plans: Map<String, String>): JsonElement {
    if (plans.isEmpty()) return this
    return when (this) {
        is JsonObject -> JsonObject(mapValues { (key, value) ->
            if (key in sourceKeys && value is JsonPrimitive && value.isString) {
                plans[value.content.trim()]?.let { JsonPrimitive(it) } ?: value
            } else value.withBattlePlans(plans)
        })
        is JsonArray -> JsonArray(map { it.withBattlePlans(plans) })
        is JsonPrimitive -> this
    }
}

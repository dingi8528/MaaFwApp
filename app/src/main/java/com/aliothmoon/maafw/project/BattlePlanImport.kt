package com.aliothmoon.maafw.project

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.constant.AppFiles
import com.aliothmoon.maafw.constant.AppPaths
import com.aliothmoon.maafw.i18n.UiText
import com.aliothmoon.maafw.i18n.uiTextFormatted
import com.aliothmoon.maafw.i18n.uiTextFromProject
import com.aliothmoon.maafw.i18n.uiTextJoin
import com.aliothmoon.maafw.i18n.uiTextOf
import com.aliothmoon.maafw.util.displayName
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

internal class BattlePlanImport(private val context: Context) {
    private val pi = File(AppPaths.ROOT, AppFiles.PI_DIR)

    suspend fun read(uri: Uri): Plan = withContext(Dispatchers.IO) {
        val name = context.contentResolver.displayName(uri).orEmpty()
        val type = context.contentResolver.getType(uri)
        val selectedAsJson = name.endsWith(".json", ignoreCase = true) || type == "application/json"
        val raw = context.contentResolver.openInputStream(uri)?.use {
            it.readLimited(if (selectedAsJson) MAX_BATTLE_PLAN_BYTES else MAX_IMAGE_BYTES)
        } ?: throw BattlePlanImportException(R.string.battle_plan_unreadable)
        val jsonBomLength = bomLength(raw)
        val json = if (selectedAsJson || looksLikeJson(raw, jsonBomLength)) {
            if (raw.size > MAX_BATTLE_PLAN_BYTES) throw BattlePlanImportException(R.string.battle_plan_size)
            if (jsonBomLength > 0) raw.copyOfRange(jsonBomLength, raw.size) else raw
        } else {
            readShareImage(raw)
        }
        val data = parsePlan(json)
        val team = data["team"] as? JsonObject
        val title = team?.text("name")?.trim()?.takeIf { it.isNotEmpty() }
            ?: name.substringBeforeLast('.').trim().takeIf { it.isNotEmpty() }
        val names = loadServantNames()
        val members = listOf("onFieldSvts", "backupSvts").flatMap { key ->
            val slots = (team?.get(key) as? JsonArray).orEmpty()
            List(3) { index ->
                val member = slots.getOrNull(index) as? JsonObject
                val id = member?.text("svtId")
                val label = when {
                    id == null && member?.text("supportType") != "friend" -> uiTextFormatted("—")
                    id == null -> uiTextOf(R.string.battle_plan_any_support)
                    else -> names[id]?.let(::uiTextFromProject) ?: uiTextOf(R.string.battle_plan_servant_id, id)
                }
                val support = member?.text("supportType")
                if (support in setOf("friend", "npc", "fixed") && id != null) {
                    uiTextOf(R.string.battle_plan_support, label)
                } else label
            }
        }
        val (turnCount, turns) = summarizeTurns((data["actions"] as? JsonArray).orEmpty())
        Plan(title?.take(120), members, turnCount, turns, json)
    }

    suspend fun save(plan: Plan): String = withContext(Dispatchers.IO) {
        val folder = File(pi, "config/Battle")
        if (!File(pi, "interface.json").isFile) {
            throw BattlePlanImportException(R.string.battle_plan_project_unavailable)
        }
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) {
            throw IOException("Cannot create the battle plan directory")
        }
        val base = plan.title.orEmpty().take(36).map { if (it.isLetterOrDigit() || it == '-') it else '_' }
            .joinToString("").trim('_').ifEmpty { "MaaFGO" }
        val fileName = "${base}_${sha256(plan.bytes).copyOf(12).hex()}.json"
        val target = File(folder, fileName).toPath()
        val temporary = Files.createTempFile(folder.toPath(), ".import-", ".tmp")
        try {
            Files.write(temporary, plan.bytes)
            try {
                Files.move(temporary, target)
            } catch (e: FileAlreadyExistsException) {
                if (Files.size(target) != plan.bytes.size.toLong() ||
                    !Files.readAllBytes(target).contentEquals(plan.bytes)
                ) throw e
            }
            fileName
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun loadServantNames(): Map<String, String> {
        return try {
            val data = Json.parseToJsonElement(File(pi, "agent/custom/servant_list.json").readText()) as JsonObject
            (data["servants"] as? JsonArray).orEmpty().mapNotNull {
                val entry = it as? JsonObject ?: return@mapNotNull null
                val id = entry.text("id") ?: return@mapNotNull null
                val name = entry.text("name") ?: return@mapNotNull null
                id to name
            }.toMap()
        } catch (_: IOException) {
            emptyMap()
        } catch (_: SerializationException) {
            emptyMap()
        }
    }

    private fun summarizeTurns(actions: List<kotlinx.serialization.json.JsonElement>): Pair<Int, List<UiText>> {
        val turns = mutableListOf<UiText>()
        val steps = mutableListOf<UiText>()
        var turnCount = 0
        var stepCount = 0
        fun finishTurn() {
            if (turnCount < MAX_PREVIEW_TURNS) {
                val summary = uiTextJoin(*steps.toTypedArray(), separator = " · ")
                turns.add(if (stepCount > steps.size) uiTextJoin(summary, uiTextFormatted("…"), separator = " ") else summary)
            }
            turnCount++
            steps.clear()
            stepCount = 0
        }
        for (value in actions) {
            val action = value as? JsonObject ?: continue
            val type = action.text("type") ?: continue
            if (turnCount < MAX_PREVIEW_TURNS && steps.size < 12) {
                val slot = action.slot("svt")
                steps.add(when (type) {
                    "skill" -> {
                        val skill = action.slot("skill")
                        if (slot == null) uiTextOf(R.string.battle_plan_master_skill, skill ?: "?")
                        else uiTextOf(R.string.battle_plan_skill, slot, skill ?: "?")
                    }
                    "attack" -> {
                        val cards = (action["attacks"] as? JsonArray).orEmpty().take(3).map { card ->
                            val item = card as? JsonObject
                            val cardSlot = item?.slot("svt")
                            if ((item?.get("isTD") as? JsonPrimitive)?.booleanOrNull == true) {
                                uiTextOf(R.string.battle_plan_np, cardSlot ?: "?")
                            } else uiTextOf(R.string.battle_plan_normal_card)
                        }
                        if (cards.isEmpty()) uiTextOf(R.string.battle_plan_auto_cards)
                        else uiTextJoin(*cards.toTypedArray(), separator = " → ")
                    }
                    "retire" -> uiTextOf(R.string.battle_plan_retire, slot ?: "?")
                    else -> uiTextOf(R.string.battle_plan_other_action)
                })
            }
            stepCount++
            if (type == "attack") finishTurn()
        }
        if (stepCount != 0) finishTurn()
        return turnCount to turns
    }

    internal class Plan(
        val title: String?,
        val members: List<UiText>,
        val turnCount: Int,
        val turns: List<UiText>,
        val bytes: ByteArray,
    )

    companion object {
        private const val MAX_PREVIEW_TURNS = 20
        private const val MAX_IMAGE_BYTES = 16 * 1024 * 1024
        private const val MAX_PIXEL_COUNT = 20_000_000
        private val UTF8_BOM = listOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte())

        internal fun bomLength(bytes: ByteArray): Int = if (bytes.take(3) == UTF8_BOM) 3 else 0

        private fun looksLikeJson(bytes: ByteArray, offset: Int): Boolean {
            for (index in offset until bytes.size) {
                when (bytes[index].toInt().toChar()) {
                    ' ', '\r', '\n', '\t' -> continue
                    '{', '[' -> return true
                    else -> return false
                }
            }
            return false
        }

        internal fun parsePlan(bytes: ByteArray): JsonObject {
            val data = try {
                val json = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
                Json.parseToJsonElement(json) as? JsonObject
            } catch (_: SerializationException) {
                null
            } catch (_: CharacterCodingException) {
                null
            } ?: throw BattlePlanImportException(R.string.battle_plan_invalid_json)

            val team = data["team"]
            val actions = data["actions"]
            if (team !is JsonObject && actions !is JsonArray && data["maaAdvancedStrategy"] !is JsonObject ||
                team != null && team != JsonNull && team !is JsonObject ||
                actions != null && actions != JsonNull && actions !is JsonArray ||
                (team as? JsonObject)?.let { roster ->
                    listOf("onFieldSvts", "backupSvts").any { key ->
                        val slots = roster[key]
                        slots != null && slots != JsonNull &&
                            (slots !is JsonArray || slots.any { it != JsonNull && it !is JsonObject })
                    }
                } == true
            ) throw BattlePlanImportException(R.string.battle_plan_invalid_json)
            return data
        }

        internal fun InputStream.readLimited(limit: Int): ByteArray {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = read(buffer)
                if (count < 0) break
                if (output.size() + count > limit) throw BattlePlanImportException(R.string.battle_plan_size)
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }

        private suspend fun readShareImage(raw: ByteArray): ByteArray {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width <= 0 || height <= 0) throw BattlePlanImportException(R.string.battle_plan_unreadable_image)
            if (width.toLong() * height > MAX_PIXEL_COUNT || maxOf(width, height) > 30_000) {
                throw BattlePlanImportException(R.string.battle_plan_image_size)
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = maxOf(1, Integer.highestOneBit(width / 1200))
            }
            val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size, options)
                ?: throw BattlePlanImportException(R.string.battle_plan_unreadable_image)
            try {
                return withContext(Dispatchers.Default) { scanShareImage(bitmap) }
            } finally {
                bitmap.recycle()
            }
        }

        private suspend fun scanShareImage(bitmap: Bitmap): ByteArray {
            val found = mutableSetOf<String>()
            val maxWidth = bitmap.width
            val maxHeight = bitmap.height
            val tileHeight = maxOf(1, (maxWidth * 0.65).toInt())
            val step = maxOf(1, tileHeight / 2)
            val reader = QRCodeMultiReader()
            val hints = mapOf(DecodeHintType.TRY_HARDER to true)
            val coroutine = currentCoroutineContext()
            fun scan(left: Int, width: Int) {
                val pixels = IntArray(width * minOf(tileHeight, maxHeight))
                for (bottom in maxHeight downTo 1 step step) {
                    coroutine.ensureActive()
                    val top = maxOf(0, bottom - tileHeight)
                    val lines = bottom - top
                    bitmap.getPixels(pixels, 0, width, left, top, width, lines)
                    val source = RGBLuminanceSource(width, lines, pixels)
                    try {
                        reader.decodeMultiple(BinaryBitmap(HybridBinarizer(source)), hints)
                            .mapNotNullTo(found) { it.text?.takeIf { text -> text.startsWith("MFGS") } }
                    } catch (_: NotFoundException) {
                        // Most of the image contains the visual guide.
                    }
                    if (top == 0) break
                }
            }
            val columnWidth = minOf(maxWidth, maxWidth / 2 + maxOf(1, maxWidth / 20))
            scan(0, columnWidth)
            scan(maxWidth - columnWidth, columnWidth)
            return try {
                BattlePlanShare.decode(found)
            } catch (e: BattlePlanImportException) {
                if (e.messageId !in setOf(R.string.battle_plan_no_codes, R.string.battle_plan_no_data_codes,
                        R.string.battle_plan_incomplete)) throw e
                scan(0, maxWidth)
                BattlePlanShare.decode(found)
            }
        }

        private fun JsonObject.text(key: String): String? =
            (get(key) as? JsonPrimitive)?.takeIf { it != JsonNull }?.content

        private fun JsonObject.slot(key: String): String? =
            (get(key) as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..5 }?.plus(1)?.toString()
    }
}

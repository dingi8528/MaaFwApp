package com.aliothmoon.maafw.project

import com.aliothmoon.maafw.R
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal const val MAX_BATTLE_PLAN_BYTES = 4 * 1024 * 1024

internal class BattlePlanImportException(val messageId: Int, vararg val args: Any) : Exception()

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

/** MaaFGO 一图流 v1，对应 agent/battle_editor/share_image.py。 */
internal object BattlePlanShare {
    private val block = Regex("""MFGS1\|([0-9a-f]{16})\|([0-9]{1,2})\|([0-9]{1,2})\|([A-Za-z0-9_-]{1,384})""")

    fun decode(blocks: Set<String>): ByteArray {
        val markers = blocks.filter { it.startsWith("MFGS") }
        if (markers.isEmpty()) throw BattlePlanImportException(R.string.battle_plan_no_codes)
        val chunks = sortedMapOf<Int, String>()
        var group: String? = null
        var total = 0
        for (marker in markers) {
            if (marker == "MFGS-IMAGE:1") continue
            if (marker.startsWith("MFGS-IMAGE:") || Regex("""MFGS[2-9][0-9]*\|.*""").matches(marker)) {
                throw BattlePlanImportException(R.string.battle_plan_version)
            }
            val (id, position, count, chunk) = block.matchEntire(marker)?.destructured
                ?: throw BattlePlanImportException(R.string.battle_plan_integrity)
            val index = position.toInt()
            val size = count.toInt()
            if (size !in 1..24 || index !in 0 until size) {
                throw BattlePlanImportException(R.string.battle_plan_integrity)
            }
            if (group != null && group != id) {
                throw BattlePlanImportException(R.string.battle_plan_mixed)
            }
            if (group != null && total != size || chunks[index]?.let { it != chunk } == true) {
                throw BattlePlanImportException(R.string.battle_plan_integrity)
            }
            group = id
            total = size
            chunks[index] = chunk
        }
        if (group == null) throw BattlePlanImportException(R.string.battle_plan_no_data_codes)
        if (chunks.size != total) {
            throw BattlePlanImportException(R.string.battle_plan_incomplete, chunks.size, total)
        }

        val packet = try {
            Base64.getUrlDecoder().decode(chunks.values.joinToString(""))
        } catch (_: IllegalArgumentException) {
            throw BattlePlanImportException(R.string.battle_plan_integrity)
        }
        if (packet.size <= 32 || sha256(packet).copyOf(8).hex() != group) {
            throw BattlePlanImportException(R.string.battle_plan_integrity)
        }
        val result = inflate(packet)
        if (!MessageDigest.isEqual(packet.copyOf(32), sha256(result))) {
            throw BattlePlanImportException(R.string.battle_plan_integrity)
        }
        return result
    }

    private fun inflate(packet: ByteArray): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(packet, 32, packet.size - 32)
            val output = ByteArray(MAX_BATTLE_PLAN_BYTES + 1)
            var length = 0
            while (!inflater.finished() && length < output.size) {
                val read = inflater.inflate(output, length, output.size - length)
                if (read == 0) break
                length += read
            }
            if (!inflater.finished() || inflater.remaining != 0 || length > MAX_BATTLE_PLAN_BYTES) {
                throw BattlePlanImportException(R.string.battle_plan_integrity)
            }
            return output.copyOf(length)
        } catch (_: DataFormatException) {
            throw BattlePlanImportException(R.string.battle_plan_integrity)
        } finally {
            inflater.end()
        }
    }
}

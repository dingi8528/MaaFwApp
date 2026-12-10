package com.aliothmoon.maafw.project

import com.aliothmoon.maafw.R
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BattlePlanShareTest {
    private val json = """{"team":{"name":"双月神","onFieldSvts":[{"svtId":200900}]},"actions":[{"type":"attack","attacks":[]}],"future":null}"""
        .encodeToByteArray()

    @Test
    fun completePacketRetainsOriginalUtf8AndUnknownFields() {
        val blocks = encode(json)
        val decoded = BattlePlanShare.decode((listOf("MFGS-IMAGE:1") + blocks.reversed()).toSet())
        assertArrayEquals(json, decoded)
        assertEquals(setOf("team", "actions", "future"), BattlePlanImport.parsePlan(decoded).keys)
    }

    @Test
    fun missingPartAndMixedPlansAreRejected() {
        val blocks = encode(json)
        assertError(R.string.battle_plan_incomplete) { BattlePlanShare.decode(blocks.dropLast(1).toSet()) }
        assertError(R.string.battle_plan_mixed) {
            BattlePlanShare.decode((blocks + encode("""{"team":{"name":"另一队"}}""".encodeToByteArray())).toSet())
        }
    }

    @Test
    fun damagedDataAndTrailingCompressedBytesAreRejected() {
        assertError(R.string.battle_plan_integrity) {
            BattlePlanShare.decode(encode(json, ByteArray(32)).toSet())
        }
        assertError(R.string.battle_plan_integrity) {
            BattlePlanShare.decode(encode(json, trailer = byteArrayOf(0)).toSet())
        }
    }

    @Test
    fun configurationBackupAndMalformedBattleJsonAreRejected() {
        for (invalid in listOf("""{"config":{}}""", """{"team":[],"actions":[]}""", """{"team":{},"actions":"anything"}""")) {
            assertError(R.string.battle_plan_invalid_json) { BattlePlanImport.parsePlan(invalid.encodeToByteArray()) }
        }
    }

    private fun assertError(expected: Int, action: () -> Unit) {
        assertEquals(expected, assertThrows(BattlePlanImportException::class.java) { action() }.messageId)
    }

    private fun encode(raw: ByteArray, digest: ByteArray = sha256(raw), trailer: ByteArray = byteArrayOf()): List<String> {
        val compressed = ByteArrayOutputStream().also { bytes ->
            DeflaterOutputStream(bytes).use { it.write(raw) }
        }.toByteArray()
        val packet = digest + compressed + trailer
        val group = sha256(packet).copyOf(8).hex()
        val chunks = Base64.getUrlEncoder().withoutPadding().encodeToString(packet).chunked(80)
        return chunks.mapIndexed { index, body -> "MFGS1|$group|$index|${chunks.size}|$body" }
    }
}

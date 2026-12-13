package com.aliothmoon.maafw.runner

import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.project.BattlePlanImportException
import com.aliothmoon.maafw.project.MAX_BATTLE_PLAN_BYTES
import java.io.File
import java.util.Base64
import java.util.Random
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BattlePlanTransferTest {
    @get:Rule val temp = TemporaryFolder()

    private fun collect(vararg sources: String): Map<String, String> {
        val patches = sources.map {
            buildJsonObject { put("chaldea_import_source", JsonPrimitive(it)) }
        }
        return collectBattlePlans(temp.root, listOf(RuntimeTask("test", "entry", patches)))
    }

    private fun saved(name: String, json: String): File =
        File(temp.root, "config/Battle/$name").apply { parentFile!!.mkdirs(); writeText(json) }

    private fun unpack(data: String): String {
        assertTrue(data.startsWith("data=G"))
        val zipped = Base64.getUrlDecoder().decode(data.substring(6))
        return GZIPInputStream(zipped.inputStream()).use { it.readBytes().decodeToString() }
    }

    @Test
    fun linksIdsInlineInputsAndExternalPathsAreNotOpenedByApp() {
        assertTrue(collect("", "72100", "94146007", "https://link.chaldea.center/laplace/share?id=1",
            "?id=23", "id=23", "data=GH4sI", "GH4sIA", "H4sIa+", "../other.json",
            "/sdcard/Download/team.json", "content://files/1").isEmpty())
    }

    @Test
    fun legacyNamesBomAndStrategyOnlyDocumentsSurvive() {
        val raw = """{"actions":[],"maaAdvancedStrategy":{"test":true}}"""
        saved("旧队.json", "\uFEFF$raw")
        for (source in listOf("旧队", "旧队.json", "config/Battle/旧队.json", "./config/Battle/旧队")) {
            assertEquals(raw, unpack(collect(" $source ").getValue(source)))
        }
        val changed = """{"team":{"name":"改过的队伍"}}"""
        saved("旧队.json", changed)
        assertEquals(changed, unpack(collect("旧队").getValue("旧队")))
    }

    @Test
    fun localDocumentShadowsPresetEvenOnReadFailure() {
        val preset = temp.newFile("example.json")
        val target = File(temp.root, "resource/base/battle_presets/example.json")
        target.parentFile!!.mkdirs()
        preset.copyTo(target)
        assertTrue(collect("example.json").isEmpty())
        saved("example.json", "{")
        assertError(R.string.battle_run_invalid, "example.json")
        saved("example.json", """{"team":{}}""")
        assertEquals(1, collect("example.json").size)
    }

    @Test
    fun missingInvalidAndOversizedFilesAreDistinguished() {
        assertError(R.string.battle_run_missing, "missing.json")
        saved("broken.json", "[]")
        assertError(R.string.battle_run_invalid, "broken.json")
        saved("large.json", " ".repeat(MAX_BATTLE_PLAN_BYTES + 1))
        assertError(R.string.battle_plan_size, "large.json")
    }

    @Test
    fun limitsApplyToCompressedTotalAndRepeatedSourcesOnlyCountOnce() {
        val noise = Base64.getEncoder().encodeToString(ByteArray(120_000).also { Random(1).nextBytes(it) })
        saved("a.json", """{"team":{},"note":"$noise"}""")
        saved("b.json", """{"team":{},"note":"b$noise"}""")
        assertEquals(1, collect("a.json", "a.json").size)
        assertError(R.string.battle_run_too_large, "a.json", "b.json")
    }

    private fun assertError(id: Int, vararg names: String) {
        val error = assertThrows(BattlePlanImportException::class.java) { collect(*names) }
        assertEquals(id, error.messageId)
    }
}

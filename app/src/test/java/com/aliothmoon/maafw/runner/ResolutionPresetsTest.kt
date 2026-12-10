package com.aliothmoon.maafw.runner

import com.aliothmoon.maafw.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class ResolutionPresetsTest {

    @Test
    fun `内置两档是 720P@240 与 1080P@280`() {
        assertEquals(
            listOf("1280x720@240", "1920x1080@280"),
            ResolutionPresets.builtIn.map { it.id },
        )
    }

    @Test
    fun `配方配置覆盖内置预设，第一项是默认`() {
        val expected = ResolutionPresets.parse(BuildConfig.MAFW_RESOLUTION_PRESETS.toList())
            .ifEmpty { ResolutionPresets.builtIn }
        assertEquals(expected, ResolutionPresets.available)
        assertEquals(expected.first(), ResolutionPresets.default)
    }

    @Test
    fun `按 id 取预设，找不到或为空落到默认档`() {
        ResolutionPresets.available.forEach { preset ->
            assertEquals(preset, ResolutionPresets.resolve(preset.id))
        }
        assertEquals(ResolutionPresets.default, ResolutionPresets.resolve(""))
        assertEquals(ResolutionPresets.default, ResolutionPresets.resolve(null))
        assertEquals(ResolutionPresets.default, ResolutionPresets.resolve("unknown-preset"))
    }

    @Test
    fun `拆配方编码，拆不开的跳过`() {
        val parsed = ResolutionPresets.parse(listOf("2K|2560|1440|320", "broken", "x|1|a|2"))
        assertEquals(listOf(ResolutionPreset("2K", DisplayResolution(2560, 1440), 320)), parsed)
    }
}

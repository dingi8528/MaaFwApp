package com.aliothmoon.maafw.domain

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.*
import org.junit.Test

class BackgroundGameTest {
    private fun channel(name: String, component: String, action: String = "StartApp") =
        OptionCaseDefinition(name, name, null, buildJsonObject {
            putJsonObject("打开游戏") {
                putJsonObject("action") {
                    put("type", action)
                    putJsonObject("param") { put("package", component) }
                }
            }
        }, emptyList())

    private val project = ProjectDefinition(
        name = "MaaFgo", version = null,
        resources = listOf(ResourceDefinition("cn", listOf("resource/cn")), ResourceDefinition("jp", listOf("resource/jp"))),
        tasks = emptyList(), groups = emptyList(), templates = emptyList(),
        options = mapOf("包名" to OptionDefinition.Select("包名", "包名", null, listOf(
            channel("B服", "com.bilibili.fatego/.UnityPlayerNativeActivity"),
            channel("华为服", "com.bilibili.fgo.huawei"),
            channel("日服", "com.aniplex.fategrandorder/jp.delightworks.Fgo.player.AndroidPlugin"),
            channel("invalid", "com.example; bogus"),
            channel("stop", "com.example", "StopApp"),
        ), "B服")),
    )

    @Test fun launchOptionsComeOnlyFromCurrentServer() {
        assertEquals(listOf("B服", "华为服"), project.backgroundGames("cn").map { it.channel })
        assertEquals("日服", project.backgroundGames("jp").single().channel)
        assertTrue(project.backgroundGames(null).isEmpty())
        assertTrue(project.copy(options = emptyMap()).backgroundGames("cn").isEmpty())
    }

    @Test fun preferLoginWithoutMixingServers() {
        val cn = project.backgroundGames("cn")
        assertEquals("华为服", cn.preferredGame("华为服", "B服")?.channel)
        assertEquals("B服", cn.preferredGame(null, "B服")?.channel)
        assertNull(cn.preferredGame(null, null))
        assertEquals("日服", project.backgroundGames("jp").preferredGame("B服", "B服")?.channel)
    }
}

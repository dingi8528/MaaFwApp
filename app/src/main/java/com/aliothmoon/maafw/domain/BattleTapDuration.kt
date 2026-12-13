package com.aliothmoon.maafw.domain

import kotlinx.serialization.Serializable

/** 仅用于攻击、普通指令卡和宝具。配置持久化与任务传输均使用枚举名。 */
@Serializable
enum class BattleTapDuration {
    DEFAULT,
    FRAME_RATE,
    FAST;

    companion object {
        fun parse(raw: String): BattleTapDuration = entries.firstOrNull { it.name == raw } ?: DEFAULT
    }
}

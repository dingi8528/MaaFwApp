package com.aliothmoon.maafw.bridge;

import com.aliothmoon.maafw.domain.BattleTapDuration;
import com.aliothmoon.maafw.remote.internal.ActivityUtils.TapFocus;

/** 只补足按住时间的差额，不缩短已经配置的长按。 */
final class TapHoldPolicy {

    static final long FLOOR_MS = 200;
    static final long CAP_MS = 500;
    static final int FRAMES = 3;
    // 由驱动定时的攻击、指令卡、宝具与 Agent 约定使用 contact 9。
    static final int BATTLE_CONTACT = 9;

    static long minHoldMs(float fps, TapFocus focus, BattleTapDuration duration) {
        if (focus != TapFocus.UNKNOWN) {
            return withFrameGuard(fps, focus == TapFocus.GAME ? 100L : 275L);
        }
        return switch (duration) {
            case DEFAULT -> CAP_MS;
            case FRAME_RATE -> minHoldMs(fps);
            case FAST -> 100L;
        };
    }

    private TapHoldPolicy() {
    }

    static long minHoldMs(float fps) {
        return withFrameGuard(fps, FLOOR_MS);
    }

    private static long withFrameGuard(float fps, long floor) {
        if (!(fps > 0f) || !Float.isFinite(fps)) {
            return floor;
        }
        long frames = (long) Math.ceil(FRAMES * 1000.0 / fps);
        return Math.max(floor, Math.min(CAP_MS, frames));
    }

    /** 还需补等多久才能抬起；已按够时为 0 */
    static long padMs(long heldMs, float fps) {
        return Math.max(0L, minHoldMs(fps) - heldMs);
    }
}

package com.aliothmoon.maafw.bridge;

import com.aliothmoon.maafw.remote.internal.ActivityUtils.TapFocus;

/** 只补足按住时间的差额，保留低帧率三帧保护和已配置的长按。 */
final class TapHoldPolicy {

    static final long FLOOR_MS = 200;
    static final long CAP_MS = 500;
    static final int FRAMES = 3;
    // 仅开启加速时，Agent 对攻击、指令卡、宝具约定使用 contact 9。
    static final int BATTLE_CONTACT = 9;

    static long minHoldMs(float fps, TapFocus focus, boolean battle) {
        if (focus == TapFocus.UNKNOWN) return battle ? CAP_MS : minHoldMs(fps);
        long floor = focus == TapFocus.GAME ? 100L : 275L;
        return withFrameGuard(fps, floor);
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

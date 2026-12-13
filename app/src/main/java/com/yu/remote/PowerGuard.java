package com.yu.remote;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 电源动作的跨页面标记：设备管理页下发重启 / 关机时置位，
 * 首页据此抑制自动适配与失败态渲染，避免重启期间白扫 254 台主机。
 */
final class PowerGuard {

    /** 电源动作进行中（含等待重连），期间忽略重复点击。 */
    static final AtomicBoolean ACTION_BUSY = new AtomicBoolean(false);
    /** 电源动作过渡期：设备重启 / 关机导致的连接抖动不算真实故障。 */
    static final AtomicBoolean TRANSITION = new AtomicBoolean(false);

    private PowerGuard() {
    }

    static boolean blocked() {
        return ACTION_BUSY.get() || TRANSITION.get();
    }
}

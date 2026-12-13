package com.yu.remote;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 授权激活页（P1-5）的触发门。
 *
 * 需求：页面在常规 UI 里默认隐藏、不给入口；只在「网页端触发需要输入激活码的授权流程」
 * （即设备 license.valid == false，网页控制台弹授权门）时同步拉起。因此这里只做三件事：
 *
 * 1. 防重复：页面已在顶上时不再重复启动（SHOWING）；
 * 2. 防连环弹：用户关闭 / 取消后，同一轮「未激活」状态里不再打扰（DISMISSED）；
 * 3. 状态一致性：授权变有效即视为本轮结束，复位抑制，允许下一轮再弹。
 */
final class ActivationGate {

    /** 激活页是否在栈顶，避免同一触发源连续启动多个实例。 */
    private static final AtomicBoolean SHOWING = new AtomicBoolean(false);
    /** 用户已关闭 / 取消：本轮未激活状态内不再自动弹出。 */
    private static final AtomicBoolean DISMISSED = new AtomicBoolean(false);

    private ActivationGate() {
    }

    static void onShowing() {
        SHOWING.set(true);
    }

    static void onHidden() {
        SHOWING.set(false);
    }

    /** 用户主动关闭 / 取消：记住「本轮别再弹」。 */
    static void dismiss() {
        DISMISSED.set(true);
    }

    /**
     * 授权状态回读。有效 → 本轮结束，复位抑制；
     * 无效 → 维持现状（用户若已取消，不会被轮询再次拉起）。
     */
    static void onLicenseValid(boolean valid) {
        if (valid) {
            DISMISSED.set(false);
        }
    }

    /**
     * 用户重新打开网页控制台 = 重新进入授权流程入口，
     * 此时解除此前的取消抑制，允许再次同步弹出。
     */
    static void onAuthorizationFlowReentered() {
        DISMISSED.set(false);
    }

    /** 是否允许此刻自动弹出激活页。 */
    static boolean mayPrompt() {
        return !SHOWING.get() && !DISMISSED.get();
    }

    static boolean isShowing() {
        return SHOWING.get();
    }
}

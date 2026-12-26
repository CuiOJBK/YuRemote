package com.yu.remote;

import android.content.Context;

import java.util.concurrent.Executor;

/**
 * 组件对宿主能力的唯一依赖面（方案 B §4.3）：弹窗/Intent 等由组件直接以 {@link #context()} 构造，不为弹窗加方法。
 */
interface HostEnv {

    /** 宿主 Activity（Dialog/Intent/Toast 用）。 */
    Context context();

    /** 当前后台地址（ApiClient.baseUrl()）。 */
    String baseUrl();

    /** 与现有一致的短 toast（主线程）。 */
    void toast(String msg);

    /** 写 LogPanel.shared().add（与现状 log() 行为一致）。 */
    void log(String line);

    /** 主线程 Handler 投递（现 main.post）。 */
    void postUi(Runnable r);

    /** 现有网络线程池（轻请求用；不新建线程池）。 */
    Executor io();
}

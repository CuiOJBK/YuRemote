package com.yu.remote;

/** 全局常量：只放跨 Activity 共享、且不该各写一份的值。 */
final class AppConfig {

    /** 内置默认地址：设备控制台默认主机名与端口。 */
    static final String DEFAULT_BASE = "http://aiassistance-v2.local:8080";

    /** 控制台默认落在热键页。 */
    static final String CONSOLE_ROUTE = "/#/control/hotkeys";

    /** 自动适配默认端口。 */
    static final int DEFAULT_ADAPT_PORT = 8080;

    private AppConfig() {
    }
}

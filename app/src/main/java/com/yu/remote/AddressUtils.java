package com.yu.remote;

/** 地址字符串处理：解析主机、替换端口、拼接端口列表。 */
final class AddressUtils {

    private AddressUtils() {
    }

    /** 取出主机名。支持带 scheme 的完整地址，也支持 192.168.1.5:8080 这种裸写法。 */
    static String hostOf(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        String value = url.trim();
        int schemeEnd = value.indexOf("://");
        if (schemeEnd > 0) {
            value = value.substring(schemeEnd + 3);
        }
        int slash = value.indexOf('/');
        if (slash >= 0) {
            value = value.substring(0, slash);
        }
        int colon = value.lastIndexOf(':');
        if (colon > 0) {
            value = value.substring(0, colon);
        }
        return value;
    }

    /** 把 URL 的端口换成指定端口，scheme 保持不变。 */
    static String withPort(String url, int port) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        boolean secure = url.startsWith("https://");
        String value = url;
        int schemeEnd = value.indexOf("://");
        if (schemeEnd > 0) {
            value = value.substring(schemeEnd + 3);
        }
        int slash = value.indexOf('/');
        if (slash >= 0) {
            value = value.substring(0, slash);
        }
        int colon = value.lastIndexOf(':');
        if (colon > 0) {
            value = value.substring(0, colon);
        }
        return (secure ? "https" : "http") + "://" + value + ":" + port;
    }

    /** 端口数组拼成 8080/80 形式，用于日志与提示。 */
    static String joinPorts(int[] ports) {
        if (ports == null || ports.length == 0) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < ports.length; i++) {
            if (i > 0) {
                builder.append('/');
            }
            builder.append(ports[i]);
        }
        return builder.toString();
    }
}

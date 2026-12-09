package com.yu.remote;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;

/**
 * 极简 mDNS（RFC 6762）A 记录解析器。
 *
 * 为什么需要它：Android 的系统 resolver 不解析 .local 主机名（实测 `ping aiassistance-v2.local`
 * 直接返回 unknown host），而 java.net.URL 走的就是系统 resolver。这里自己向 224.0.0.251:5353
 * 发一条 mDNS 查询，把 A 记录（Type 1）读回来，从而让 `http://xxx.local:8080` 在安卓上可用。
 *
 * 注意：Android 默认会过滤组播回包，必须持有 MulticastLock 才能收到响应。
 */
public final class MdnsResolver {

    private static final String MDNS_GROUP = "224.0.0.251";
    private static final int MDNS_PORT = 5353;
    private static final long CACHE_TTL_MS = 60000L;

    private static WifiManager.MulticastLock multicastLock;
    /** acquire 引用计数：多个 Activity 同时存活时，任一销毁都不能提前释放锁。 */
    private static int lockRefs = 0;
    private static final Map<String, CacheEntry> CACHE = new HashMap<String, CacheEntry>();

    private MdnsResolver() {
    }

    /** 在 Activity.onCreate 调用，获取组播锁；失败不影响其它功能。 */
    public static synchronized void acquire(Context context) {
        if (context == null) {
            return;
        }
        if (multicastLock != null) {
            lockRefs++;
            return;
        }
        try {
            WifiManager wifi = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wifi == null) {
                return;
            }
            WifiManager.MulticastLock lock = wifi.createMulticastLock("yu-remote-mdns");
            lock.setReferenceCounted(false);
            lock.acquire();
            multicastLock = lock;
            lockRefs = 1;
        } catch (Exception ignored) {
            multicastLock = null;
            lockRefs = 0;
        }
    }

    /** 与 acquire 配对；只有最后一个持有者销毁时才真正释放锁。 */
    public static synchronized void release() {
        if (lockRefs <= 0) {
            return;
        }
        lockRefs--;
        if (lockRefs > 0) {
            return;
        }
        try {
            if (multicastLock != null && multicastLock.isHeld()) {
                multicastLock.release();
            }
        } catch (Exception ignored) {
            // 释放失败不影响退出
        } finally {
            multicastLock = null;
            lockRefs = 0;
        }
    }

    /**
     * 解析 host 的 A 记录。命中缓存直接返回；解析不到返回 null（不抛异常）。
     */
    public static InetAddress resolve(String host, int timeoutMs) {
        if (host == null) {
            return null;
        }
        String key = host.toLowerCase();
        synchronized (CACHE) {
            CacheEntry entry = CACHE.get(key);
            if (entry != null && System.currentTimeMillis() - entry.at < CACHE_TTL_MS) {
                return entry.address;
            }
        }

        byte[] query = buildQuery(host);
        if (query.length == 0) {
            return null;
        }
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setSoTimeout(Math.max(200, timeoutMs));
            InetAddress group = InetAddress.getByName(MDNS_GROUP);
            socket.send(new DatagramPacket(query, query.length, group, MDNS_PORT));

            long deadline = System.currentTimeMillis() + Math.max(200, timeoutMs);
            byte[] buffer = new byte[1500];
            while (System.currentTimeMillis() < deadline) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (java.net.SocketTimeoutException e) {
                    break;
                }
                byte[] data = new byte[packet.getLength()];
                System.arraycopy(packet.getData(), packet.getOffset(), data, 0, packet.getLength());
                InetAddress found = parseA(data, host);
                if (found != null) {
                    synchronized (CACHE) {
                        CACHE.put(key, new CacheEntry(found, System.currentTimeMillis()));
                    }
                    return found;
                }
            }
        } catch (Exception ignored) {
            // 网络异常按解析失败处理
        } finally {
            if (socket != null) {
                socket.close();
            }
        }
        return null;
    }

    /** 清空缓存，地址疑似变化时调用。 */
    public static void clearCache() {
        synchronized (CACHE) {
            CACHE.clear();
        }
    }

    // ------------------------------------------------------------ 报文构造

    private static byte[] buildQuery(String host) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(0); // ID 高位
        out.write(0); // ID 低位
        out.write(0); // Flags: 标准查询
        out.write(0);
        out.write(0); // QDCOUNT = 1
        out.write(1);
        out.write(0); // ANCOUNT
        out.write(0);
        out.write(0); // NSCOUNT
        out.write(0);
        out.write(0); // ARCOUNT
        out.write(0);

        String name = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        for (String label : name.split("\\.")) {
            byte[] bytes = toAscii(label);
            // DNS label 最长 63 字节；超长会截断长度字节并生成畸形查询包。
            if (bytes.length == 0 || bytes.length > 63) {
                return new byte[0];
            }
            out.write(bytes.length);
            out.write(bytes, 0, bytes.length);
        }
        out.write(0); // 名字结束

        out.write(0); // QTYPE = A(1)
        out.write(1);
        out.write(0); // QCLASS = IN(1)，不带 unicast-response 位
        out.write(1);
        return out.toByteArray();
    }

    private static byte[] toAscii(String label) {
        try {
            return label.getBytes("US-ASCII");
        } catch (java.io.UnsupportedEncodingException e) {
            return label.getBytes();
        }
    }

    // ------------------------------------------------------------ 报文解析

    private static InetAddress parseA(byte[] data, String expectHost) {
        try {
            if (data.length < 12) {
                return null;
            }
            int qdCount = readU16(data, 4);
            int anCount = readU16(data, 6);
            int offset = 12;
            for (int i = 0; i < qdCount; i++) {
                NameResult question = readName(data, offset);
                if (question == null) {
                    return null;
                }
                offset = question.next + 4; // 跳过 QTYPE/QCLASS
            }
            for (int i = 0; i < anCount && offset < data.length; i++) {
                NameResult answer = readName(data, offset);
                if (answer == null || answer.next + 10 > data.length) {
                    return null;
                }
                int type = readU16(data, answer.next);
                int klass = readU16(data, answer.next + 2) & 0x7FFF;
                int rdLength = readU16(data, answer.next + 8);
                int rdataOffset = answer.next + 10;
                if (type == 1 && klass == 1 && rdLength == 4 && rdataOffset + 4 <= data.length) {
                    boolean nameMatches = expectHost.equalsIgnoreCase(answer.name)
                            || expectHost.equalsIgnoreCase(answer.name + ".local")
                            || (answer.name + ".local").equalsIgnoreCase(expectHost);
                    if (nameMatches) {
                        byte[] ip = new byte[]{
                                data[rdataOffset], data[rdataOffset + 1],
                                data[rdataOffset + 2], data[rdataOffset + 3]};
                        return InetAddress.getByAddress(ip);
                    }
                }
                offset = rdataOffset + rdLength;
            }
        } catch (Exception ignored) {
            // 报文畸形按未命中处理
        }
        return null;
    }

    private static final class NameResult {
        final String name;
        final int next;

        NameResult(String name, int next) {
            this.name = name;
            this.next = next;
        }
    }

    /** 读取域名，支持 0xC0 压缩指针。 */
    private static NameResult readName(byte[] data, int offset) {
        StringBuilder builder = new StringBuilder();
        int cursor = offset;
        int next = -1;
        int guard = 0;
        while (cursor < data.length && guard++ < 128) {
            int length = data[cursor] & 0xFF;
            if (length == 0) {
                cursor++;
                if (next < 0) {
                    next = cursor;
                }
                break;
            }
            if ((length & 0xC0) == 0xC0) {
                if (cursor + 1 >= data.length) {
                    return null;
                }
                int pointer = ((length & 0x3F) << 8) | (data[cursor + 1] & 0xFF);
                if (next < 0) {
                    next = cursor + 2;
                }
                if (pointer >= data.length || pointer == cursor) {
                    break;
                }
                cursor = pointer;
                continue;
            }
            if (cursor + 1 + length > data.length) {
                return null;
            }
            if (builder.length() > 0) {
                builder.append('.');
            }
            for (int i = 0; i < length; i++) {
                builder.append((char) (data[cursor + 1 + i] & 0xFF));
            }
            cursor += 1 + length;
        }
        if (next < 0) {
            next = cursor;
        }
        return new NameResult(builder.toString(), next);
    }

    private static int readU16(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static final class CacheEntry {
        final InetAddress address;
        final long at;

        CacheEntry(InetAddress address, long at) {
            this.address = address;
            this.at = at;
        }
    }
}

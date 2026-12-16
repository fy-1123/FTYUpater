package com.ftysync.client;

import com.ftysync.core.Addresses;
import net.minecraftforge.network.NetworkConstants;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * 服务器 ping 广告：把本机的同步服务地址编码进 Forge DisplayTest 的版本字符串。
 *
 * <p>服务器启动时由 {@code ServerSyncRuntime} 调用 {@link #setSource(String)}；
 * 客户端在 forging list ping 时通过本模组自己的 DisplayTest 读到它（见 docs/protocol.md §4）。</p>
 *
 * <p>{@link #marker()} 的取值：</p>
 * <ul>
 *   <li>{@code v2|http://192.168.1.5:8081}：可用同步源；</li>
 *   <li>{@code IGNORESERVERONLY}（Forge 常量）：有 FTYUpater 但没有对外公布地址。</li>
 * </ul>
 *
 * <p>地址一律先经 {@link Addresses#normalizeBaseUrl(String)} 规整：服主手填时最常见的两种
 * 写法问题——漏 {@code http://}、IPv6 没加方括号——都能在这一步修好。修不好就如实回退成
 * 「没有同步源」，并且<b>记一条日志</b>：静默降级会让服主以为广告发出去了，
 * 实际上每个客户端都只看到「这个服务器没有同步地址」。</p>
 */
public final class SyncAdvert {

    private static volatile String marker = NetworkConstants.IGNORESERVERONLY;

    /** 最近一次设置地址失败的原因；成功时为空串。给启动日志用。 */
    private static volatile String lastRejection = "";

    private SyncAdvert() {
    }

    /**
     * 设置当前广告地址；地址非法或为空时回退成「没有同步源」。
     *
     * @return true 表示广告地址已生效；false 表示回退成了「没有同步源」
     */
    public static boolean setSource(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            marker = NetworkConstants.IGNORESERVERONLY;
            lastRejection = "同步地址为空";
            return false;
        }
        Optional<String> normalized = Addresses.normalizeBaseUrl(baseUrl);
        if (normalized.isEmpty()) {
            marker = NetworkConstants.IGNORESERVERONLY;
            lastRejection = "同步地址无法解析：" + baseUrl;
            return false;
        }
        try {
            marker = AdvertParser.format(normalized.get());
            lastRejection = "";
            return true;
        } catch (IllegalArgumentException e) {
            marker = NetworkConstants.IGNORESERVERONLY;
            lastRejection = "同步地址不合法：" + e.getMessage();
            return false;
        }
    }

    /** 清空广告（服务器停止或关闭广播时调用）。 */
    public static void clear() {
        marker = NetworkConstants.IGNORESERVERONLY;
        lastRejection = "";
    }

    /** 当前 DisplayTest 版本字符串。 */
    public static String marker() {
        return marker;
    }

    /** 最近一次 {@link #setSource(String)} 失败的原因；成功时为空串。 */
    public static String lastRejection() {
        return lastRejection;
    }

    /**
     * 探测本机一个合适的局域网地址，拼成 {@code http://ip:port}。
     *
     * <p>优先 IPv4（客户端与服务器的网络栈对它的支持最没疑问）；没有 IPv4 时才退到 IPv6，
     * 并且<b>必须加方括号</b>——{@code http://fe80::1:8081} 这种串在 {@code URI} 眼里
     * 主机名是 null，客户端会拿着一个「看起来正常」的地址反复失败。</p>
     *
     * <p>IPv6 只接受非回环、非链路本地的地址：链路本地（fe80::/10）带 zone id，
     * 拼进 URL 需要百分号转义，跨机器基本用不了。</p>
     *
     * @return 探测失败返回 null
     */
    public static String detectLocalUrl(int port) {
        List<String> ipv6Candidates = new ArrayList<>();
        try {
            for (NetworkInterface networkInterface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!networkInterface.isUp() || networkInterface.isLoopback()) {
                    continue;
                }
                for (InetAddress address : Collections.list(networkInterface.getInetAddresses())) {
                    if (address.isLoopbackAddress() || address.isAnyLocalAddress()) {
                        continue;
                    }
                    if (address instanceof Inet4Address) {
                        if (address.isSiteLocalAddress()) {
                            return Addresses.baseUrl(address.getHostAddress(), port);
                        }
                    } else if (address instanceof Inet6Address) {
                        if (address.isLinkLocalAddress()) {
                            continue;
                        }
                        ipv6Candidates.add(address.getHostAddress());
                    }
                }
            }
        } catch (SocketException ignored) {
            // 探测失败按「没有局域网地址」处理
        }
        if (!ipv6Candidates.isEmpty()) {
            return Addresses.baseUrl(ipv6Candidates.get(0), port);
        }
        return null;
    }
}

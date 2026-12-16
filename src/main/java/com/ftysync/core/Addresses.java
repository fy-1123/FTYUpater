package com.ftysync.core;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Optional;

/**
 * 主机地址与 URL 的规整。
 *
 * <p>存在的理由是一个真实踩过的坑：IPv6 地址在 URL 里必须带方括号，
 * 写成 {@code http://::1:8081} 时 {@link URI#create(String)} <b>不会报错</b>，
 * 但 {@code getHost()} 返回 {@code null}、{@code getPort()} 返回 {@code -1}——
 * 于是「拼好的地址」看起来完全正常，直到 HttpClient 真正发请求才失败，
 * 而且报出来的错跟「地址写错了」毫无关系。</p>
 *
 * <p>所以凡是要把「主机 + 端口」拼成 URL 的地方，都必须经过
 * {@link #hostForUrl(String)}；凡是从配置里读进来的地址，都必须经过
 * {@link #normalizeBaseUrl(String)}。</p>
 */
public final class Addresses {

    private Addresses() {
    }

    /** 去掉 IPv6 字面量外面的方括号：{@code [::1] → ::1}。非 IPv6 原样返回。 */
    public static String stripBrackets(String host) {
        if (host == null) {
            return null;
        }
        String value = host.trim();
        if (value.length() >= 2 && value.charAt(0) == '[' && value.charAt(value.length() - 1) == ']') {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    /**
     * 是不是一个 IPv6 字面量。
     *
     * <p>判据就是「含冒号」——主机名与 IPv4 都不含冒号，而 IPv6 一定含。
     * 唯一需要小心的是已经带方括号的情况，这里先剥掉再判。</p>
     */
    public static boolean isIpv6Literal(String host) {
        String value = stripBrackets(host);
        return value != null && value.indexOf(':') >= 0;
    }

    /**
     * 把主机名转成可以直接放进 URL 的形式：IPv6 补上方括号，其余原样。
     *
     * <p>{@code 127.0.0.1 → 127.0.0.1}、{@code ::1 → [::1]}、
     * {@code [::1] → [::1]}（已经是括号形式就不重复加）。</p>
     */
    public static String hostForUrl(String host) {
        if (host == null) {
            return null;
        }
        String value = host.trim();
        if (value.isEmpty()) {
            return value;
        }
        if (value.charAt(0) == '[') {
            return value;
        }
        if (value.indexOf(':') >= 0) {
            return "[" + value + "]";
        }
        return value;
    }

    /** 拼 {@code http://host:port}，IPv6 自动加方括号。 */
    public static String baseUrl(String host, int port) {
        return "http://" + hostForUrl(host) + ":" + port;
    }

    /**
     * 规整一个「同步源根地址」。
     *
     * <p>能修的修，修不了的返回空：</p>
     * <ul>
     *   <li>首尾空白、尾随 {@code /} 去掉；</li>
     *   <li>漏了 {@code http://} 的补上（服主手填时最常见的漏写）；</li>
     *   <li>IPv6 没加方括号的补上（{@code http://::1:8081 → http://[::1]:8081}）；</li>
     *   <li>scheme 不是 http(s)、没有主机名的，返回空——这种只能让服主自己改。</li>
     * </ul>
     */
    public static Optional<String> normalizeBaseUrl(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String value = raw.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            return Optional.empty();
        }
        // 漏写 scheme：交给 bracketAuthority 判断这串到底是「主机:端口」还是「裸 IPv6」，
        // 判不出来就返回空让调用方报错，不猜。
        if (!value.contains("://")) {
            String repaired = bracketAuthority(value);
            if (repaired == null) {
                return Optional.empty();
            }
            value = "http://" + repaired;
        }
        String scheme = value.substring(0, value.indexOf("://"));
        if (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https")) {
            return Optional.empty();
        }
        // authority 里的裸 IPv6 补方括号
        String repaired = repairAuthority(value, scheme);
        if (repaired == null) {
            return Optional.empty();
        }
        try {
            URI uri = new URI(repaired);
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return Optional.empty();
            }
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
        return Optional.of(repaired);
    }

    /**
     * 给 authority 里的裸 IPv6 补方括号。{@code http://::1:8081/api → http://[::1]:8081/api}。
     *
     * @return 修好（或本来就正常）的完整 URL；无法判断时返回 null
     */
    private static String repairAuthority(String url, String scheme) {
        String rest = url.substring(scheme.length() + 3);
        int slash = rest.indexOf('/');
        String authority = slash < 0 ? rest : rest.substring(0, slash);
        String path = slash < 0 ? "" : rest.substring(slash);
        if (authority.isEmpty()) {
            return null;
        }
        String fixed = bracketAuthority(authority);
        if (fixed == null) {
            return null;
        }
        return scheme + "://" + fixed + path;
    }

    /**
     * 把 authority 里没加方括号的 IPv6 补上括号；其余原样返回。
     *
     * <p>关键是要分清「主机:端口」和「裸 IPv6」——两者都含冒号。规则：</p>
     * <ul>
     *   <li>没有冒号，或已经以 {@code [} 开头：原样；</li>
     *   <li>冒号前只有一段（{@code 127.0.0.1:8081}、{@code example.com:8081}）：主机:端口；</li>
     *   <li>末段不是数字（{@code 2001:db8::abcd}）：整串是地址；</li>
     *   <li>末段是数字、但冒号前那一段本身以 {@code :} 结尾（{@code 2001:db8::1}）：
     *       那个数字是地址的末段，不是端口，整串仍是地址；</li>
     *   <li>其余（{@code ::1:8081}、{@code 2001:db8::a:8081}）：<b>真的分不清</b>是
     *       「地址 {@code ::1:8081}」还是「地址 {@code ::1} 的 8081 端口」。</li>
     * </ul>
     *
     * <p>最后一种情况返回 null 让调用方报错，而不是猜一个。猜错的代价是客户端连到
     * 一个完全不相干的地方去——这比「请把地址写清楚」难查得多。</p>
     *
     * @return 补好括号的 authority；无法判断时返回 null
     */
    private static String bracketAuthority(String authority) {
        if (authority.charAt(0) == '[') {
            return authority;
        }
        if (authority.indexOf(':') < 0) {
            return authority;
        }
        int lastColon = authority.lastIndexOf(':');
        String head = authority.substring(0, lastColon);
        String tail = authority.substring(lastColon + 1);
        if (!isAllDigits(tail)) {
            // 末段不是纯数字，不可能是端口
            return "[" + authority + "]";
        }
        if (colonCount(authority) == 1) {
            // 只有一个冒号：主机名 / IPv4 + 端口
            return authority;
        }
        if (head.endsWith(":")) {
            // 末段那个数字属于地址本身，例如 2001:db8::1 或 ::1
            return "[" + authority + "]";
        }
        // 分不清，交给调用方报错
        return null;
    }

    private static int colonCount(String value) {
        int count = 0;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == ':') {
                count++;
            }
        }
        return count;
    }

    private static boolean isAllDigits(String value) {
        if (value.isEmpty() || value.length() > 5) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}

package com.ftysync.core;

import java.net.BindException;
import java.net.SocketException;
import java.net.UnknownHostException;

/**
 * 把「监听失败」翻译成服主看得懂的话。
 *
 * <p>原来只有一个 {@code catch (BindException)} 打「端口已被占用」——但同一个异常类
 * 还覆盖了另外两种情况，而且它们的修法完全不同：</p>
 * <ul>
 *   <li>{@code Address already in use} —— 端口被别的程序占了，换端口；</li>
 *   <li>{@code Cannot assign requested address} —— 这台机器上根本没有那个地址，
 *       典型是 {@code bindAddress} 填了别的机器的 IP，或者填了没启用的 IPv6 地址；</li>
 *   <li>{@code Permission denied} —— 端口号太小（1024 以下），换大端口或用管理员身份。</li>
 * </ul>
 * <p>另有 {@code Unresolved address}（主机名解析不出来，比如把域名填进了 bindAddress）
 * 与 {@code UnknownHostException}。分不清这几种，服主只能对着「端口占用」四个字干瞪眼。</p>
 */
public record BindFailure(Kind kind, String summary, String hint) {

    public enum Kind {
        /** 端口被占用。 */
        PORT_IN_USE,
        /** 本机没有这个地址。 */
        CANNOT_ASSIGN,
        /** 主机名解析不出来。 */
        UNRESOLVED,
        /** 权限不足（通常是 1024 以下的端口）。 */
        PERMISSION,
        /** 其他。 */
        OTHER
    }

    public BindFailure {
        summary = summary == null ? "" : summary;
        hint = hint == null ? "" : hint;
    }

    /**
     * 按异常类型与消息判断到底出了什么事。
     *
     * @param bindAddress 配置里的监听地址（可能为空 = 所有网卡）
     * @param port        配置里的端口
     * @param error       真正的异常
     */
    public static BindFailure classify(String bindAddress, int port, Throwable error) {
        String shownBind = bindAddress == null || bindAddress.isBlank() ? "(所有网卡)" : bindAddress;
        String detail = error == null ? "" : String.valueOf(error.getMessage());
        String lower = detail.toLowerCase(java.util.Locale.ROOT);

        if (error instanceof UnknownHostException || lower.contains("unresolved")) {
            return new BindFailure(Kind.UNRESOLVED,
                    "无法解析监听地址 " + shownBind,
                    "server.bindAddress 只能填本机的 IP 或主机名，不能填域名或别的机器的地址。"
                            + "\n· 想监听所有网卡：bindAddress = \"0.0.0.0\""
                            + "\n· 只监听本机：bindAddress = \"127.0.0.1\""
                            + "\n· IPv6：bindAddress = \"::\"（所有）或 \"::1\"（仅本机）");
        }
        if (lower.contains("cannot assign requested address")) {
            return new BindFailure(Kind.CANNOT_ASSIGN,
                    "本机没有地址 " + shownBind + "，无法监听",
                    "这个地址不属于本机，或者对应的网卡没启用。"
                            + "\n· 想监听所有网卡：bindAddress = \"0.0.0.0\""
                            + "\n· 只监听本机：bindAddress = \"127.0.0.1\""
                            + "\n· 用 IPv6 时确认系统已启用 IPv6，且填的是本机地址");
        }
        if (lower.contains("permission denied") || lower.contains("access denied")) {
            return new BindFailure(Kind.PERMISSION,
                    "没有权限监听端口 " + port,
                    "1024 以下的端口在多数系统上要特权身份。"
                            + "\n· 换一个 1024 以上的端口：server.httpPort（建议 8081、21001 之类）"
                            + "\n· 或关掉同步：server.enabled = false");
        }
        if (error instanceof BindException || lower.contains("address already in use")) {
            return new BindFailure(Kind.PORT_IN_USE,
                    "端口 " + port + " 已被占用",
                    "查占用者：netstat -ano | findstr :" + port
                            + "\n· 换端口：config/ftyupater-server.toml 里的 server.httpPort"
                            + "\n· 或关掉同步：server.enabled = false");
        }
        if (error instanceof SocketException) {
            return new BindFailure(Kind.OTHER,
                    "无法在 " + shownBind + ":" + port + " 上启动 HTTP 服务",
                    "原始错误：" + detail
                            + "\n· 检查 server.bindAddress 与 server.httpPort"
                            + "\n· 或关掉同步：server.enabled = false");
        }
        return new BindFailure(Kind.OTHER,
                "无法在 " + shownBind + ":" + port + " 上启动 HTTP 服务",
                "原始错误：" + detail
                        + "\n· 检查 server.bindAddress 与 server.httpPort"
                        + "\n· 或关掉同步：server.enabled = false");
    }

    /** 给日志用的多行文案：首行是结论，后续每行统一缩进两个空格。 */
    public String describe() {
        StringBuilder text = new StringBuilder(summary);
        if (!hint.isEmpty()) {
            for (String line : hint.split("\n")) {
                text.append("\n  ").append(line);
            }
        }
        return text.toString();
    }
}

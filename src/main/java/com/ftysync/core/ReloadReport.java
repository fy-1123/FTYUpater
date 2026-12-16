package com.ftysync.core;

import java.util.List;

/**
 * {@code /ftyupater reload} 的结果，同时也是给服主看的文案。
 *
 * <p>单独抽成 record 而不是在指令层拼字符串，理由和 {@link PublishReport} 一样：
 * 重载要碰磁盘和网络，没法纯 JVM 单测，但「到底该说什么」能测——而且日志与指令
 * 输出共用一份文案，才不会两边说法不一致。</p>
 *
 * @param ok        是否成功（没有改动也算成功）
 * @param restarted 是否真的重建了运行时（配置有变化才会）
 * @param running   重载之后同步服务是否在跑
 * @param changes   变化了的配置项，形如 {@code httpPort：8081 → 8082}
 * @param error     失败原因；成功时为空串
 */
public record ReloadReport(boolean ok, boolean restarted, boolean running,
                           List<String> changes, String error) {

    public ReloadReport {
        changes = changes == null ? List.of() : List.copyOf(changes);
        error = error == null ? "" : error;
    }

    public static ReloadReport unchanged(boolean running) {
        return new ReloadReport(true, false, running, List.of(), "");
    }

    public static ReloadReport restarted(boolean running, List<String> changes) {
        return new ReloadReport(true, true, running, changes, "");
    }

    public static ReloadReport failure(String error) {
        return new ReloadReport(false, false, false, List.of(), error);
    }

    /** 单行摘要，进日志用。 */
    public String oneLine() {
        if (!ok) {
            return "配置重载失败：" + error;
        }
        if (!restarted) {
            return "配置重载：没有变化";
        }
        return "配置重载：已按新配置重建（" + String.join("；", changes) + "）";
    }

    /** 多行文案，进指令输出用。 */
    public String describe() {
        if (!ok) {
            return "配置重载失败：" + error;
        }
        StringBuilder text = new StringBuilder();
        if (!restarted) {
            text.append("配置没有变化，同步服务保持原样");
            text.append(running ? "（运行中）。" : "（未运行）。");
            return text.toString();
        }
        text.append("配置已重载，同步服务按新配置重建。");
        if (!changes.isEmpty()) {
            text.append("\n  · 变化：").append(String.join("\n  · 变化：", changes));
        }
        if (running) {
            text.append("\n  · 服务在跑，客户端现在就能连");
        } else {
            text.append("\n  · 服务没起来，看服务器日志里的具体原因");
        }
        return text.toString();
    }
}

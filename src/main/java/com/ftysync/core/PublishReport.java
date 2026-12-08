package com.ftysync.core;

/**
 * 一次发布的结果，给指令输出与日志共用。
 *
 * <p>为什么单独抽出来：发布本身要碰磁盘和网络，没法在纯 JVM 单测里跑；
 * 但「发布完之后该跟服主说什么」这段文案是纯字符串拼装，抽出来就能测，
 * 也免得指令层和日志层各写一份、慢慢说岔。</p>
 *
 * @param ok            是否成功
 * @param newGeneration 是否开了新代际（内容没变时为 false，表示复用了上一代）
 * @param generation    当前代际 ID（失败时为空串）
 * @param fileCount     清单里的文件数
 * @param bundleCount   打包归档数（0 表示没有小文件可打）
 * @param elapsedMs     耗时（毫秒）
 * @param error         失败原因（成功时为空串）
 */
public record PublishReport(boolean ok, boolean newGeneration, String generation,
                            int fileCount, int bundleCount, long elapsedMs, String error) {

    public PublishReport {
        generation = generation == null ? "" : generation;
        error = error == null ? "" : error;
        if (fileCount < 0) {
            fileCount = 0;
        }
        if (bundleCount < 0) {
            bundleCount = 0;
        }
        if (elapsedMs < 0) {
            elapsedMs = 0;
        }
    }

    public static PublishReport success(boolean newGeneration, String generation,
                                        int fileCount, int bundleCount, long elapsedMs) {
        return new PublishReport(true, newGeneration, generation, fileCount, bundleCount, elapsedMs, "");
    }

    public static PublishReport failure(String error, long elapsedMs) {
        return new PublishReport(false, false, "", 0, 0, elapsedMs, error);
    }

    /** 单行摘要，进日志用。 */
    public String oneLine() {
        if (!ok) {
            return "发布失败（" + seconds() + "）: " + error;
        }
        return "已" + (newGeneration ? "发布新代际 " : "确认代际 ")
                + generation + "（" + fileCount + " 个文件"
                + (bundleCount > 0 ? "，" + bundleCount + " 个打包归档" : "")
                + "，" + seconds() + "）";
    }

    /** 多行说明，进指令输出用。服主看一眼就知道这次到底动了什么。 */
    public String describe() {
        if (!ok) {
            return "发布失败（" + seconds() + "）：" + error
                    + "\n  · 内容没动，客户端仍可正常同步上一代。";
        }
        StringBuilder sb = new StringBuilder();
        if (newGeneration) {
            sb.append("已发布新代际 ").append(generation);
        } else {
            sb.append("内容没有变化，沿用当前代际 ").append(generation);
        }
        sb.append('\n').append("  · 文件：").append(fileCount).append(" 个");
        if (bundleCount > 0) {
            sb.append("，其中 ").append(bundleCount).append(" 个打包归档（小文件合并传输）");
        }
        sb.append('\n').append("  · 耗时：").append(seconds());
        return sb.toString();
    }

    private String seconds() {
        if (elapsedMs < 1000L) {
            return elapsedMs + " 毫秒";
        }
        return String.format(java.util.Locale.ROOT, "%.1f 秒", elapsedMs / 1000.0);
    }
}

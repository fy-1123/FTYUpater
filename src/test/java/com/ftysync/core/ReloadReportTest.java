package com.ftysync.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ReloadReport} 的文案与边界。
 *
 * <p>为什么值得测：服主敲完 {@code /ftyupater reload}，屏幕上那几行就是他判断
 * 「要不要重启服务器」的唯一依据。说成「已重载」但其实服务没起来，他会去查客户端；
 * 说成「失败」但其实只是没变化，他会白折腾一遍配置。</p>
 */
class ReloadReportTest {

    @Test
    void unchangedSaysNothingChangedAndKeepsRunningState() {
        ReloadReport report = ReloadReport.unchanged(true);

        assertTrue(report.ok());
        assertFalse(report.restarted());
        assertTrue(report.running());
        assertTrue(report.changes().isEmpty());

        String text = report.describe();
        assertTrue(text.contains("配置没有变化"), text);
        assertTrue(text.contains("运行中"), text);
    }

    @Test
    void unchangedWhenServiceWasDownSaysSo() {
        String text = ReloadReport.unchanged(false).describe();

        assertTrue(text.contains("配置没有变化"), text);
        assertTrue(text.contains("未运行"), text);
    }

    @Test
    void restartedListsEveryChange() {
        ReloadReport report = ReloadReport.restarted(true,
                List.of("httpPort：8081 → 8082", "bindAddress：0.0.0.0 → 127.0.0.1"));

        assertTrue(report.ok());
        assertTrue(report.restarted());
        assertTrue(report.running());

        String text = report.describe();
        assertTrue(text.contains("配置已重载"), text);
        assertTrue(text.contains("httpPort：8081 → 8082"), text);
        assertTrue(text.contains("bindAddress：0.0.0.0 → 127.0.0.1"), text);
        assertTrue(text.contains("客户端现在就能连"), text);
    }

    @Test
    void restartedButNotRunningPointsAtLog() {
        String text = ReloadReport.restarted(false, List.of("enabled：true → false")).describe();

        assertTrue(text.contains("配置已重载"), text);
        // 重建了但没起来：必须明确告诉服主去看日志，而不是让他以为一切正常
        assertTrue(text.contains("服务没起来"), text);
        assertTrue(text.contains("服务器日志"), text);
    }

    @Test
    void failureKeepsReason() {
        ReloadReport report = ReloadReport.failure("配置文件读不了：AccessDeniedException");

        assertFalse(report.ok());
        assertFalse(report.restarted());
        assertFalse(report.running());
        assertTrue(report.describe().contains("配置文件读不了"), report.describe());
        assertTrue(report.oneLine().contains("配置文件读不了"), report.oneLine());
    }

    @Test
    void oneLineStaysOneLine() {
        ReloadReport report = ReloadReport.restarted(true,
                List.of("httpPort：8081 → 8082", "clientpackFolder：clientpack → pack"));

        String line = report.oneLine();
        assertFalse(line.contains("\n"), line);
    }

    @Test
    void nullsAreNormalized() {
        ReloadReport report = new ReloadReport(true, true, true, null, null);

        assertTrue(report.changes().isEmpty());
        assertEquals("", report.error());
    }

    @Test
    void changesAreDefensivelyCopied() {
        java.util.List<String> mutable = new java.util.ArrayList<>(List.of("a：1 → 2"));
        ReloadReport report = ReloadReport.restarted(true, mutable);

        mutable.add("b：3 → 4");

        assertEquals(1, report.changes().size());
    }
}

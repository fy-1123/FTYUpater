package com.ftysync.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PublishReport} 的文案与边界。
 *
 * <p>为什么值得测：这段字符串是服主唯一的反馈渠道。发布到底开没开新代际、
 * 是不是复用了上一代、失败原因是什么，全看它——说岔了服主会去查不存在的问题。</p>
 */
class PublishReportTest {

    @Test
    void newGenerationSaysPublished() {
        PublishReport report = PublishReport.success(true, "20261208-120000-abcd1234", 42, 3, 1500L);

        assertTrue(report.ok());
        assertTrue(report.newGeneration());
        assertEquals("20261208-120000-abcd1234", report.generation());
        assertEquals(42, report.fileCount());
        assertEquals(3, report.bundleCount());

        String text = report.describe();
        assertTrue(text.contains("已发布新代际"), text);
        assertTrue(text.contains("20261208-120000-abcd1234"), text);
        assertTrue(text.contains("42 个"), text);
        assertTrue(text.contains("3 个打包归档"), text);
        assertTrue(text.contains("1.5 秒"), text);
    }

    @Test
    void unchangedContentSaysReusedGeneration() {
        PublishReport report = PublishReport.success(false, "20261208-120000-abcd1234", 42, 0, 300L);

        String text = report.describe();
        // 内容没变时绝不能说「已发布新代际」——服主会以为客户端该重下，白折腾一遍
        assertTrue(text.contains("内容没有变化"), text);
        assertFalse(text.contains("已发布新代际"), text);
        assertTrue(text.contains("沿用当前代际"), text);
        assertFalse(text.contains("打包归档"), text);
    }

    @Test
    void failureKeepsReasonAndSaysOldGenerationStillWorks() {
        PublishReport report = PublishReport.failure("磁盘满了", 800L);

        assertFalse(report.ok());
        String text = report.describe();
        assertTrue(text.contains("发布失败"), text);
        assertTrue(text.contains("磁盘满了"), text);
        assertTrue(text.contains("仍可正常同步上一代"), text);
    }

    @Test
    void oneLineStaysOneLine() {
        PublishReport ok = PublishReport.success(true, "g1", 10, 2, 5000L);
        PublishReport bad = PublishReport.failure("坏了", 100L);

        assertFalse(ok.oneLine().contains("\n"), ok.oneLine());
        assertFalse(bad.oneLine().contains("\n"), bad.oneLine());
        assertTrue(ok.oneLine().contains("5.0 秒"), ok.oneLine());
    }

    @Test
    void millisecondTimingIsReadable() {
        String text = PublishReport.success(true, "g", 1, 0, 850L).describe();
        // 不足一秒时说毫秒，别显示成「0.9 秒」这种看不出快慢的数
        assertTrue(text.contains("850 毫秒"), text);
        assertFalse(text.contains("0.8 秒"), text);
    }

    @Test
    void negativeNumbersAreClamped() {
        // 失败路径传 0 就够了；真传负数也不该把「-1 个文件」这种话端到服主脸上
        PublishReport report = new PublishReport(false, false, null, -5, -2, -100L, null);

        assertEquals(0, report.fileCount());
        assertEquals(0, report.bundleCount());
        assertEquals(0, report.elapsedMs());
        assertEquals("", report.generation());
        assertEquals("", report.error());
    }
}

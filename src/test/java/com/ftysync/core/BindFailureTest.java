package com.ftysync.core;

import org.junit.jupiter.api.Test;

import java.net.BindException;
import java.net.SocketException;
import java.net.UnknownHostException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BindFailure} 的分类。
 *
 * <p>为什么值得测：这几种失败在日志里长得几乎一样，修法却完全不同——端口被占要换端口，
 * 地址不属于本机要改 bindAddress，权限不足要换大端口。分错了，服主会沿着错误的线索
 * 查很久，而且查不到。</p>
 */
class BindFailureTest {

    @Test
    void addressAlreadyInUseIsPortConflict() {
        BindFailure failure = BindFailure.classify("0.0.0.0", 8081,
                new BindException("Address already in use: bind"));

        assertEquals(BindFailure.Kind.PORT_IN_USE, failure.kind());
        assertTrue(failure.summary().contains("8081"), failure.summary());
        // 服主要的是「怎么查是谁占了」，不是一句「端口占用」
        assertTrue(failure.hint().contains("netstat"), failure.hint());
    }

    @Test
    void cannotAssignMeansAddressNotOnThisMachine() {
        BindFailure failure = BindFailure.classify("192.168.1.99", 8081,
                new BindException("Cannot assign requested address: bind"));

        assertEquals(BindFailure.Kind.CANNOT_ASSIGN, failure.kind());
        assertTrue(failure.summary().contains("192.168.1.99"), failure.summary());
        assertTrue(failure.hint().contains("0.0.0.0"), failure.hint());
    }

    @Test
    void unresolvedAddressBlamesBindAddress() {
        // 把域名填进 bindAddress 就会走到这里
        BindFailure failure = BindFailure.classify("sync.example.com", 8081,
                new SocketException("Unresolved address"));

        assertEquals(BindFailure.Kind.UNRESOLVED, failure.kind());
        assertTrue(failure.summary().contains("sync.example.com"), failure.summary());
        assertTrue(failure.hint().contains("bindAddress"), failure.hint());
    }

    @Test
    void unknownHostExceptionIsAlsoUnresolved() {
        BindFailure failure = BindFailure.classify("nonexistent.invalid", 8081,
                new UnknownHostException("无法解析监听地址 nonexistent.invalid（server.bindAddress）"));

        assertEquals(BindFailure.Kind.UNRESOLVED, failure.kind());
    }

    @Test
    void permissionDeniedSuggestsHigherPort() {
        BindFailure failure = BindFailure.classify("0.0.0.0", 80,
                new BindException("Permission denied"));

        assertEquals(BindFailure.Kind.PERMISSION, failure.kind());
        assertTrue(failure.summary().contains("80"), failure.summary());
        assertTrue(failure.hint().contains("1024"), failure.hint());
    }

    @Test
    void blankBindAddressIsShownAsAllInterfaces() {
        BindFailure failure = BindFailure.classify("  ", 8081, new BindException("Address already in use"));

        assertFalse(failure.summary().contains("(所有网卡)") && failure.kind() == BindFailure.Kind.PORT_IN_USE,
                "端口占用时不必提监听地址");
        BindFailure unresolved = BindFailure.classify(null, 8081, new SocketException("Unresolved address"));
        assertTrue(unresolved.summary().contains("(所有网卡)"), unresolved.summary());
    }

    @Test
    void genericFailureKeepsOriginalMessage() {
        BindFailure failure = BindFailure.classify("0.0.0.0", 8081, new IllegalStateException("boom"));

        assertEquals(BindFailure.Kind.OTHER, failure.kind());
        assertTrue(failure.hint().contains("boom"), failure.hint());
    }

    @Test
    void nullErrorDoesNotBlowUp() {
        BindFailure failure = BindFailure.classify("0.0.0.0", 8081, null);

        assertEquals(BindFailure.Kind.OTHER, failure.kind());
        assertFalse(failure.describe().isEmpty());
    }

    @Test
    void describeIndentsEveryHintLine() {
        String text = BindFailure.classify("0.0.0.0", 8081, new BindException("Address already in use"))
                .describe();

        String[] lines = text.split("\n");
        assertTrue(lines.length > 1, text);
        // 首行是结论，后续每行统一缩进两个空格；hint 自己的项目符号由文案决定，
        // 这里只钉「缩进」这一条，免得给文案加一行就得改测试。
        for (int i = 1; i < lines.length; i++) {
            assertTrue(lines[i].startsWith("  "), "第 " + i + " 行没缩进：" + lines[i]);
        }
    }
}

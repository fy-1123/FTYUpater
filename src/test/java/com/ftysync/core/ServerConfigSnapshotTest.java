package com.ftysync.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ServerConfigSnapshot} 的差异比对。
 *
 * <p>为什么值得测：这段判断决定「要不要为一次配置改动断掉正在服务的 HTTP 监听」。
 * 判宽了，改个黑名单也会踢掉所有正在下载的客户端；判窄了，改了端口却还在旧端口上
 * 等连接，服主会以为热重载没生效。</p>
 */
class ServerConfigSnapshotTest {

    private static ServerConfigSnapshot sample() {
        return new ServerConfigSnapshot(true, 8081, "0.0.0.0", "clientpack", true, "");
    }

    @Test
    void identicalSnapshotsHaveNoDifferences() {
        assertTrue(sample().differences(sample()).isEmpty());
        assertTrue(sample().sameAs(sample()));
    }

    @Test
    void portChangeIsReported() {
        List<String> changes = sample().differences(
                new ServerConfigSnapshot(true, 8082, "0.0.0.0", "clientpack", true, ""));

        assertEquals(1, changes.size(), changes.toString());
        assertEquals("httpPort：8081 → 8082", changes.get(0));
    }

    @Test
    void blankAddressIsShownAsEmptyNotAsQuotes() {
        List<String> changes = sample().differences(
                new ServerConfigSnapshot(true, 8081, "", "clientpack", true, ""));

        assertEquals(1, changes.size(), changes.toString());
        assertTrue(changes.get(0).contains("(空)"), changes.get(0));
    }

    @Test
    void everyRebuildRelevantKeyIsCompared() {
        List<String> changes = sample().differences(
                new ServerConfigSnapshot(false, 9000, "127.0.0.1", "pack", false, "http://sync.example.com"));

        assertEquals(6, changes.size(), changes.toString());
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("enabled：")), changes.toString());
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("httpPort：")), changes.toString());
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("bindAddress：")), changes.toString());
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("clientpackFolder：")), changes.toString());
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("advertiseSyncSource：")), changes.toString());
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("publicSyncUrl：")), changes.toString());
    }

    @Test
    void missingPreviousSnapshotSaysSoInsteadOfListingEverything() {
        List<String> changes = sample().differences(null);

        assertEquals(1, changes.size(), changes.toString());
        assertTrue(changes.get(0).contains("没有记录到"), changes.get(0));
    }

    @Test
    void valuesAreTrimmedOnConstruction() {
        ServerConfigSnapshot snapshot = new ServerConfigSnapshot(true, 8081, "  0.0.0.0  ",
                " clientpack ", true, "  http://x  ");

        assertEquals("0.0.0.0", snapshot.bindAddress());
        assertEquals("clientpack", snapshot.clientpackFolder());
        assertEquals("http://x", snapshot.publicSyncUrl());
    }

    @Test
    void nullsBecomeEmptyStrings() {
        ServerConfigSnapshot snapshot = new ServerConfigSnapshot(true, 8081, null, null, true, null);

        assertEquals("", snapshot.bindAddress());
        assertEquals("", snapshot.clientpackFolder());
        assertEquals("", snapshot.publicSyncUrl());
        // bindAddress 与 clientpackFolder 都从有值变成空，两条都该报出来
        List<String> changes = snapshot.differences(sample());
        assertEquals(2, changes.size(), changes.toString());
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("bindAddress：")), changes.toString());
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("clientpackFolder：")), changes.toString());
    }

    @Test
    void sameAsIsFalseForDifferentSnapshot() {
        assertFalse(sample().sameAs(new ServerConfigSnapshot(true, 8081, "0.0.0.0", "pack", true, "")));
    }
}

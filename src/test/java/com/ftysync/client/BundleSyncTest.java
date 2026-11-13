package com.ftysync.client;

import com.ftysync.core.Blacklist;
import com.ftysync.core.BundlePlan;
import com.ftysync.core.BundleRef;
import com.ftysync.core.DiffEngine;
import com.ftysync.core.DiffResult;
import com.ftysync.core.LocalState;
import com.ftysync.core.PackEntry;
import com.ftysync.core.PackManifest;
import com.ftysync.core.StateStore;
import com.ftysync.core.SyncAction;
import com.ftysync.server.ContentScanner;
import com.ftysync.server.ContentStore;
import com.ftysync.server.FilePackRepository;
import com.ftysync.server.GenerationJournal;
import com.ftysync.server.GenerationStore;
import com.ftysync.server.HttpSyncServer;
import com.ftysync.server.PackPublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * bundle（小文件打包）的端到端测试。
 *
 * <p>走真实的 发布 → 打包 → HTTP 下发 → 客户端拆包 链路，验证三件事：</p>
 * <ol>
 *   <li>服务端会把小文件打成 bundle，并写进清单；</li>
 *   <li>客户端能拆包落地，最终文件内容与服务器一致；</li>
 *   <li>bundle 那条路坏掉时能退回逐文件下载——这条最重要，它保证新机制不会成为新的失败点。</li>
 * </ol>
 */
class BundleSyncTest {

    @TempDir
    Path serverDir;

    @TempDir
    Path clientDir;

    private HttpSyncServer server;
    private PackPublisher publisher;
    private String base;

    @BeforeEach
    void setUp() throws IOException {
        Path storeDir = serverDir.resolve("ftyupater");
        ContentScanner scanner = new ContentScanner(serverDir, Blacklist.empty(), Set.of("FTYUpater-2.1.0.jar"));
        ContentStore store = new ContentStore(storeDir);
        GenerationStore generations = new GenerationStore(storeDir);
        GenerationJournal journal = new GenerationJournal(storeDir.resolve("journal.jsonl"));
        publisher = new PackPublisher(scanner, store, generations, journal, "fty", "1.20.1", "forge-47.4.0", 2);
        FilePackRepository repository = new FilePackRepository(store, generations, journal, 2);
        server = new HttpSyncServer(0, "127.0.0.1", repository, "2.1.0");
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    // ---------- 小工具 ----------

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private PackManifest publish() throws IOException {
        return publisher.publish().manifest();
    }

    private StateStore stateStore() {
        return new StateStore(new SyncPaths(clientDir).stateFile());
    }

    private PackManifest fetch() {
        return PackClient.fetchManifest(base)
                .orElseThrow(() -> new AssertionError("应该能拉到清单：" + base));
    }

    private DiffResult diffOf(PackManifest manifest) throws IOException {
        LocalScanner.ScanResult scan = LocalScanner.scan(clientDir, manifest);
        LocalState state = stateStore().load();
        return DiffEngine.diff(manifest, scan.present(), scan.manualDisabled(),
                state.optOut(), state.ignored(), Set.of(), Map.of());
    }

    /** 放 n 个 clientpack 小文件（会自动被归进 bundle）。 */
    private void smallClientpackFiles(int n) throws IOException {
        for (int i = 0; i < n; i++) {
            write(serverDir, "clientpack/guns/gun" + i + "/data.json", "{\"id\":" + i + "}");
        }
    }

    // ---------- 服务端打包 ----------

    @Test
    @DisplayName("小文件会被打进 bundle，并出现在清单里")
    void publisherCreatesBundlesForSmallFiles() throws Exception {
        smallClientpackFiles(20);
        PackManifest manifest = publish();

        assertEquals(20, manifest.size());
        assertFalse(manifest.bundles().isEmpty(), "20 个小文件应该打成包");
        BundlePlan.Group expected = BundlePlan.plan(manifest.entries().values()).get(0);
        BundleRef ref = manifest.bundles().get(0);
        assertEquals(expected.members().size(), ref.count());
        assertTrue(ref.size() > 0, "归档应该有实际大小");
    }

    @Test
    @DisplayName("大文件不进 bundle，但仍逐文件下发")
    void largeFilesAreNotBundled() throws Exception {
        write(serverDir, "mods/big.jar", "B".repeat((int) BundlePlan.SMALL_MAX_BYTES + 100));
        smallClientpackFiles(5);
        PackManifest manifest = publish();

        int bundledMembers = manifest.bundles().stream().mapToInt(BundleRef::count).sum();
        assertEquals(5, bundledMembers, "只有那 5 个小文件进包，大 jar 不进");
        assertTrue(manifest.entry("mods/big.jar").isPresent());
    }

    @Test
    @DisplayName("只有单个小文件时不打包——单文件组没有价值")
    void singleSmallFileIsNotBundled() throws Exception {
        write(serverDir, "clientpack/only.json", "{}");
        PackManifest manifest = publish();

        assertTrue(manifest.bundles().isEmpty());
        assertEquals(1, manifest.size());
    }

    // ---------- 客户端拆包 ----------

    @Test
    @DisplayName("客户端拆包后文件内容与服务器一致")
    void clientUnpacksBundleIntoSameContent() throws Exception {
        smallClientpackFiles(20);
        PackManifest manifest = publish();
        assertFalse(manifest.bundles().isEmpty());

        SyncEngine.SyncReport report = new SyncEngine(base, clientDir, stateStore())
                .sync(manifest, diffOf(manifest));

        assertTrue(report.ok(), report.errors()::toString);
        for (int i = 0; i < 20; i++) {
            String relative = "guns/gun" + i + "/data.json";
            assertEquals("{\"id\":" + i + "}",
                    Files.readString(clientDir.resolve(relative), StandardCharsets.UTF_8),
                    relative + " 内容不对");
        }
    }

    @Test
    @DisplayName("混合场景：大文件 + 小文件，两种通道都用上")
    void mixedLargeAndSmallFilesBothSync() throws Exception {
        write(serverDir, "mods/big.jar", "B".repeat(300 * 1024));
        smallClientpackFiles(10);
        PackManifest manifest = publish();

        SyncEngine.SyncReport report = new SyncEngine(base, clientDir, stateStore())
                .sync(manifest, diffOf(manifest));

        assertTrue(report.ok(), report.errors()::toString);
        assertEquals(11, report.installed().size(), report.installed()::toString);
        assertEquals(300 * 1024, Files.size(clientDir.resolve("mods/big.jar")));
        for (int i = 0; i < 10; i++) {
            assertTrue(Files.isRegularFile(clientDir.resolve("guns/gun" + i + "/data.json")));
        }
    }

    @Test
    @DisplayName("清单里没有 bundles 字段（老服务端）时逐文件下载，一切照旧")
    void manifestWithoutBundlesFallsBackToPerFile() throws Exception {
        smallClientpackFiles(6);
        PackManifest withBundles = publish();
        // 模拟老服务端：把 bundles 抹掉，只留 files
        PackManifest oldStyle = new PackManifest(withBundles.packId(), withBundles.generation(),
                withBundles.parentGeneration().orElse(null), withBundles.createdAt().orElse(null),
                withBundles.minecraft().orElse(null),
                withBundles.loader().orElse(null), withBundles.entries().values().stream().toList());

        SyncEngine.SyncReport report = new SyncEngine(base, clientDir, stateStore())
                .sync(oldStyle, diffOf(oldStyle));

        assertTrue(report.ok(), report.errors()::toString);
        for (int i = 0; i < 6; i++) {
            assertTrue(Files.isRegularFile(clientDir.resolve("guns/gun" + i + "/data.json")));
        }
    }

    @Test
    @DisplayName("bundle 数量对不上时退回逐文件下载，不卡住同步")
    void mismatchedBundleCountFallsBackToPerFile() throws Exception {
        smallClientpackFiles(8);
        PackManifest manifest = publish();
        assertFalse(manifest.bundles().isEmpty());
        // 伪造一个「count 不对」的清单：客户端应该识破并走逐文件
        BundleRef wrong = new BundleRef(manifest.bundles().get(0).sha256(),
                manifest.bundles().get(0).size(), 999);
        PackManifest tampered = new PackManifest(manifest.packId(), manifest.generation(),
                manifest.parentGeneration().orElse(null), manifest.createdAt().orElse(null),
                manifest.minecraft().orElse(null),
                manifest.loader().orElse(null), manifest.entries().values().stream().toList(), java.util.List.of(wrong));

        SyncEngine.SyncReport report = new SyncEngine(base, clientDir, stateStore())
                .sync(tampered, diffOf(tampered));

        assertTrue(report.ok(), report.errors()::toString);
        assertEquals(8, report.installed().size(), "退路必须真的把 8 个文件都装上");
        for (int i = 0; i < 8; i++) {
            assertTrue(Files.isRegularFile(clientDir.resolve("guns/gun" + i + "/data.json")));
        }
    }

    @Test
    @DisplayName("bundle 下载失败时退回逐文件下载，同步仍然成功")
    void brokenBundleFallsBackToPerFile() throws Exception {
        smallClientpackFiles(5);
        PackManifest manifest = publish();
        BundleRef real = manifest.bundles().get(0);
        // 指向一个服务器上不存在的 bundle：客户端下载 404，应该退回逐文件
        BundleRef missing = new BundleRef("c".repeat(64), real.size(), real.count());
        PackManifest tampered = new PackManifest(manifest.packId(), manifest.generation(),
                manifest.parentGeneration().orElse(null), manifest.createdAt().orElse(null),
                manifest.minecraft().orElse(null),
                manifest.loader().orElse(null), manifest.entries().values().stream().toList(), java.util.List.of(missing));

        SyncEngine.SyncReport report = new SyncEngine(base, clientDir, stateStore())
                .sync(tampered, diffOf(tampered));

        assertTrue(report.ok(), report.errors()::toString);
        assertEquals(5, report.installed().size());
        for (int i = 0; i < 5; i++) {
            assertTrue(Files.isRegularFile(clientDir.resolve("guns/gun" + i + "/data.json")),
                    "第 " + i + " 个文件应该由逐文件下载补上");
        }
    }

    @Test
    @DisplayName("已同步过的客户端不会因为 bundle 重下已有文件")
    void alreadyInSyncClientDownloadsNothing() throws Exception {
        smallClientpackFiles(12);
        PackManifest manifest = publish();
        SyncEngine engine = new SyncEngine(base, clientDir, stateStore());
        SyncEngine.SyncReport first = engine.sync(manifest, diffOf(manifest));
        assertTrue(first.ok(), first.errors()::toString);

        PackManifest again = fetch();
        DiffResult diff = diffOf(again);
        SyncEngine.SyncReport second = engine.sync(again, diff);

        assertTrue(second.ok(), second.errors()::toString);
        assertEquals(0, second.installed().size());
        assertEquals(0, second.updated().size());
    }

    @Test
    @DisplayName("同一内容的多个路径（同 sha）在拆包后都能落地")
    void duplicateContentAcrossPathsIsHandled() throws Exception {
        // 三个路径同一份内容 → 同一个 sha，bundle 里只存一份
        for (int i = 0; i < 3; i++) {
            write(serverDir, "clientpack/copy" + i + ".json", "{\"same\":true}");
        }
        write(serverDir, "clientpack/other.json", "{\"other\":true}");
        PackManifest manifest = publish();

        SyncEngine.SyncReport report = new SyncEngine(base, clientDir, stateStore())
                .sync(manifest, diffOf(manifest));

        assertTrue(report.ok(), report.errors()::toString);
        assertEquals(4, report.installed().size(), report.installed()::toString);
        for (int i = 0; i < 3; i++) {
            assertEquals("{\"same\":true}",
                    Files.readString(clientDir.resolve("copy" + i + ".json"), StandardCharsets.UTF_8));
        }
    }

    @Test
    @DisplayName("清单里每个文件的 sha 与 size 在打包前后不变")
    void entriesAreUnaffectedByBundling() throws Exception {
        smallClientpackFiles(4);
        PackManifest manifest = publish();

        for (PackEntry entry : manifest.entries().values()) {
            Path source = serverDir.resolve("clientpack").resolve(entry.path());
            assertEquals(Files.size(source), entry.size(), entry.path() + " 的大小不该被打包影响");
            assertEquals(com.ftysync.core.Hash.sha256(source), entry.sha256(),
                    entry.path() + " 的哈希必须仍是原文件的哈希");
        }
        // 确认 diff 引擎仍按文件粒度工作（不因为打包就变成「整个 bundle 一个单位」）
        DiffResult diff = diffOf(manifest);
        assertEquals(4, diff.count(SyncAction.Action.INSTALL_OPTIONAL), diff.actions()::toString);
    }
}

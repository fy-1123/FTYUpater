package com.ftysync.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HashCacheTest {

    @TempDir
    Path dir;

    private Path write(String name, String content) throws IOException {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private HashCache cache() {
        return new HashCache(dir.resolve("hash-cache.json"));
    }

    @Test
    void firstLookupComputesAndRemembers() throws Exception {
        Path file = write("mods/a.jar", "AAA");
        HashCache cache = cache();

        String sha = cache.sha256Of(file, "mods/a.jar");

        assertEquals(Hash.sha256(file), sha);
        assertEquals(1, cache.size());
    }

    @Test
    void secondLookupReusesCacheWithoutReadingContent() throws Exception {
        Path file = write("mods/a.jar", "AAA");
        HashCache cache = cache();
        cache.sha256Of(file, "mods/a.jar");

        // 把内容改掉但 mtime/size 保持不变——缓存应给出旧值，证明它真的没重读文件
        FileTime mtime = Files.getLastModifiedTime(file);
        Files.writeString(file, "BBB", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, mtime);
        assertEquals(Files.size(file), 3);

        assertEquals(Hash.sha256("AAA".getBytes(StandardCharsets.UTF_8)), cache.sha256Of(file, "mods/a.jar"));
    }

    @Test
    void changedMtimeInvalidatesCache() throws Exception {
        Path file = write("mods/a.jar", "AAA");
        HashCache cache = cache();
        String first = cache.sha256Of(file, "mods/a.jar");

        Files.writeString(file, "BBBB", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5000));

        String second = cache.sha256Of(file, "mods/a.jar");
        assertNotEquals(first, second);
        assertEquals(Hash.sha256(file), second);
    }

    @Test
    void changedSizeInvalidatesCache() throws Exception {
        Path file = write("mods/a.jar", "AAA");
        HashCache cache = cache();
        String first = cache.sha256Of(file, "mods/a.jar");

        // 只改大小、把 mtime 按回原值：size 变化也必须让缓存失效
        FileTime mtime = Files.getLastModifiedTime(file);
        Files.writeString(file, "AAA-BBB", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, mtime);

        assertNotEquals(first, cache.sha256Of(file, "mods/a.jar"));
    }

    @Test
    void survivesSaveAndReload() throws Exception {
        Path file = write("mods/a.jar", "AAA");
        HashCache cache = cache();
        String sha = cache.sha256Of(file, "mods/a.jar");
        cache.save();

        HashCache reloaded = cache();
        assertEquals(1, reloaded.size());
        assertEquals(sha, reloaded.sha256Of(file, "mods/a.jar"));
    }

    @Test
    void missingCacheFileIsJustEmpty() {
        assertEquals(0, cache().size());
    }

    @Test
    void corruptCacheFileIsIgnoredNotFatal() throws Exception {
        Files.writeString(dir.resolve("hash-cache.json"), "{ not json at all", StandardCharsets.UTF_8);

        HashCache cache = cache();
        assertEquals(0, cache.size());

        Path file = write("mods/a.jar", "AAA");
        assertEquals(Hash.sha256(file), cache.sha256Of(file, "mods/a.jar"));
    }

    @Test
    void badEntryIsSkippedButGoodOnesSurvive() throws Exception {
        Path file = write("mods/a.jar", "AAA");
        String sha = Hash.sha256(file);
        long mtime = Files.getLastModifiedTime(file).toMillis();
        long size = Files.size(file);
        Files.writeString(dir.resolve("hash-cache.json"),
                "{\"version\":1,\"entries\":{"
                        + "\"mods/good.jar\":{\"mtime\":" + mtime + ",\"size\":" + size + ",\"sha256\":\"" + sha + "\"},"
                        + "\"mods/bad.jar\":{\"mtime\":1,\"size\":2,\"sha256\":\"nope\"}"
                        + "}}",
                StandardCharsets.UTF_8);

        HashCache cache = cache();
        assertEquals(1, cache.size());
        assertEquals(sha, cache.sha256Of(file, "mods/good.jar"));
    }

    @Test
    void retainOnlyDropsDeadKeys() throws Exception {
        Path a = write("mods/a.jar", "AAA");
        Path b = write("mods/b.jar", "BBB");
        HashCache cache = cache();
        cache.sha256Of(a, "mods/a.jar");
        cache.sha256Of(b, "mods/b.jar");
        assertEquals(2, cache.size());

        int dropped = cache.retainOnly(List.of("mods/a.jar"));

        assertEquals(1, dropped);
        assertEquals(1, cache.size());
    }

    @Test
    void retainOnlyKeepsEverythingWhenAllLive() throws Exception {
        Path a = write("mods/a.jar", "AAA");
        HashCache cache = cache();
        cache.sha256Of(a, "mods/a.jar");

        assertEquals(0, cache.retainOnly(List.of("mods/a.jar")));
        assertEquals(1, cache.size());
    }

    @Test
    void saveCreatesParentDirectory() throws Exception {
        Path nested = dir.resolve("deep/nested/hash-cache.json");
        HashCache cache = new HashCache(nested);
        Path file = write("mods/a.jar", "AAA");
        cache.sha256Of(file, "mods/a.jar");

        cache.save();

        assertTrue(Files.isRegularFile(nested));
    }

    @Test
    void saveLeavesNoTempFileBehind() throws Exception {
        HashCache cache = cache();
        cache.sha256Of(write("mods/a.jar", "AAA"), "mods/a.jar");

        cache.save();

        try (var stream = Files.list(dir)) {
            assertTrue(stream.noneMatch(p -> p.getFileName().toString().contains(".tmp")));
        }
    }

    @Test
    void entryRejectsNonSha() {
        assertThrows(IllegalArgumentException.class, () -> new HashCache.Entry(1L, 1L, "nope"));
        assertThrows(IllegalArgumentException.class, () -> new HashCache.Entry(1L, 1L, null));
    }

    @Test
    void entryAcceptsUppercaseSha() {
        String upper = "A".repeat(64);
        assertEquals(upper.toLowerCase(java.util.Locale.ROOT), new HashCache.Entry(1L, 1L, upper).sha256());
    }
}

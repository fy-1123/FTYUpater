package com.ftysync.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * bundles 字段的兼容性测试。
 *
 * <p>这一组测试守住的核心承诺：<b>2.0.x 老客户端必须能继续读新清单</b>。
 * 老客户端不认 bundles 字段（Gson 忽略未知字段），只读 files 逐个下载；
 * 所以 schema 必须还是 2，且 bundles 缺失/为空都不能让清单解析失败。</p>
 */
class PackManifestBundleTest {

    private static final String SHA_A = "a".repeat(64);
    private static final String SHA_B = "b".repeat(64);

    private static PackEntry entry(String path, String sha, long size) {
        return new PackEntry(path, sha, size, PackEntry.Origin.CLIENTPACK, PackEntry.Role.OPTIONAL);
    }

    private static PackManifest manifest(List<BundleRef> bundles) {
        return new PackManifest("fty", "20261113-120000-deadbeef", null, "2026-11-13T12:00:00Z",
                "1.20.1", "forge-47.4.0",
                List.of(entry("mods/a.jar", SHA_A, 10), entry("config/b.toml", SHA_B, 20)),
                bundles);
    }

    @Test
    void schemaStaysAtTwoSoOldClientsCanParse() {
        assertEquals(2, PackManifest.SCHEMA,
                "升 SCHEMA 会让 2.0.x 客户端直接拒绝解析，自举链就断了");
    }

    @Test
    void manifestWithoutBundlesSerializesAndParses() {
        PackManifest original = manifest(null);
        assertTrue(original.bundles().isEmpty());

        PackManifest parsed = PackManifest.parse(original.toJson());

        assertTrue(parsed.bundles().isEmpty());
        assertEquals(2, parsed.size());
    }

    @Test
    void bundlesSurviveRoundTrip() {
        BundleRef ref = new BundleRef(SHA_A, 4096, 12);
        PackManifest parsed = PackManifest.parse(manifest(List.of(ref)).toJson());

        assertEquals(1, parsed.bundles().size());
        assertEquals(SHA_A, parsed.bundles().get(0).sha256());
        assertEquals(4096, parsed.bundles().get(0).size());
        assertEquals(12, parsed.bundles().get(0).count());
    }

    @Test
    void jsonWithoutBundlesFieldParsesFine() {
        // 老服务端发出的清单：完全没有 bundles 这个键
        String json = """
                {
                  "schema": 2,
                  "packId": "fty",
                  "generation": "20261113-120000-deadbeef",
                  "createdAt": "2026-11-13T12:00:00Z",
                  "minecraft": "1.20.1",
                  "loader": "forge-47.4.0",
                  "files": [
                    {"path": "mods/a.jar", "sha256": "%s", "size": 10,
                     "origin": "clientpack", "role": "optional"}
                  ]
                }
                """.formatted(SHA_A);

        PackManifest parsed = PackManifest.parse(json);

        assertTrue(parsed.bundles().isEmpty());
        assertEquals(1, parsed.size());
    }

    @Test
    void unknownTopLevelFieldsAreIgnored() {
        // 反向兼容：未来的清单多了别的字段，现在的客户端也不该炸
        String json = """
                {
                  "schema": 2,
                  "packId": "fty",
                  "generation": "20261113-120000-deadbeef",
                  "createdAt": "2026-11-13T12:00:00Z",
                  "minecraft": "1.20.1",
                  "loader": "forge-47.4.0",
                  "somethingNew": {"whatever": true},
                  "files": [
                    {"path": "mods/a.jar", "sha256": "%s", "size": 10,
                     "origin": "clientpack", "role": "optional"}
                  ]
                }
                """.formatted(SHA_A);

        PackManifest parsed = PackManifest.parse(json);

        assertEquals(1, parsed.size());
    }

    @Test
    void emptyBundlesArrayIsTreatedAsNone() {
        String json = """
                {
                  "schema": 2,
                  "packId": "fty",
                  "generation": "20261113-120000-deadbeef",
                  "createdAt": "2026-11-13T12:00:00Z",
                  "minecraft": "1.20.1",
                  "loader": "forge-47.4.0",
                  "bundles": [],
                  "files": [
                    {"path": "mods/a.jar", "sha256": "%s", "size": 10,
                     "origin": "clientpack", "role": "optional"}
                  ]
                }
                """.formatted(SHA_A);

        assertTrue(PackManifest.parse(json).bundles().isEmpty());
    }

    @Test
    void illegalBundleIsRejected() {
        String json = """
                {
                  "schema": 2,
                  "packId": "fty",
                  "generation": "20261113-120000-deadbeef",
                  "createdAt": "2026-11-13T12:00:00Z",
                  "minecraft": "1.20.1",
                  "loader": "forge-47.4.0",
                  "bundles": [{"sha256": "not-a-hash", "size": 1, "count": 1}],
                  "files": []
                }
                """;

        assertThrows(ManifestException.class, () -> PackManifest.parse(json));
    }

    @Test
    void nullBundleEntryIsRejected() {
        String json = """
                {
                  "schema": 2,
                  "packId": "fty",
                  "generation": "20261113-120000-deadbeef",
                  "createdAt": "2026-11-13T12:00:00Z",
                  "minecraft": "1.20.1",
                  "loader": "forge-47.4.0",
                  "bundles": [null],
                  "files": []
                }
                """;

        assertThrows(ManifestException.class, () -> PackManifest.parse(json));
    }

    @Test
    void bundleRefRejectsNegativeNumbers() {
        assertThrows(IllegalArgumentException.class, () -> new BundleRef(SHA_A, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new BundleRef(SHA_A, 1, -1));
    }

    @Test
    void bundleRefNormalizesUppercaseSha() {
        BundleRef ref = new BundleRef(SHA_A.toUpperCase(), 1, 1);

        assertEquals(SHA_A, ref.sha256());
    }
}

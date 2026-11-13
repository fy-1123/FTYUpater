package com.ftysync.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModBootstrapTest {

    private static ModBootstrap.ServerMod mod(String version, boolean available) {
        return new ModBootstrap.ServerMod(version, "a".repeat(64), 1024,
                "/api/v1/files/" + "a".repeat(64), available, "");
    }

    // ------------------------------------------------------------ 版本比较

    @Test
    void equalVersionsCompareAsSame() {
        assertEquals(0, ModBootstrap.compareVersions("2.0.0", "2.0.0"));
        assertEquals(0, ModBootstrap.compareVersions("2.0", "2.0.0"));
        assertEquals(0, ModBootstrap.compareVersions(" 2.0.0 ", "2.0.0"));
    }

    @Test
    void patchAndMinorAreOrdered() {
        assertTrue(ModBootstrap.compareVersions("2.0.0", "2.0.1") < 0);
        assertTrue(ModBootstrap.compareVersions("2.0.1", "2.0.0") > 0);
        assertTrue(ModBootstrap.compareVersions("2.0.0", "2.1") < 0);
        assertTrue(ModBootstrap.compareVersions("1.9.9", "2.0.0") < 0);
    }

    @Test
    void numericSegmentsCompareAsNumbersNotStrings() {
        // 字典序会认为 "10" < "9"，数值比较才是对的
        assertTrue(ModBootstrap.compareVersions("2.9.0", "2.10.0") < 0);
        assertTrue(ModBootstrap.compareVersions("2.10.0", "2.9.0") > 0);
    }

    @Test
    void prereleaseSortsBeforeRelease() {
        assertTrue(ModBootstrap.compareVersions("2.0.0-beta", "2.0.0") < 0);
        assertTrue(ModBootstrap.compareVersions("2.0.0", "2.0.0-beta") > 0);
        assertTrue(ModBootstrap.compareVersions("2.0.0-alpha", "2.0.0-beta") < 0);
    }

    @Test
    void extraSegmentMakesItNewer() {
        assertTrue(ModBootstrap.compareVersions("2.0.0", "2.0.0.1") < 0);
        assertTrue(ModBootstrap.compareVersions("2.0.0.1", "2.0.0") > 0);
    }

    @Test
    void nullAndBlankAreTolerated() {
        assertEquals(0, ModBootstrap.compareVersions(null, null));
        assertEquals(0, ModBootstrap.compareVersions("", ""));
        assertTrue(ModBootstrap.compareVersions(null, "2.0.0") < 0);
        assertTrue(ModBootstrap.compareVersions("2.0.0", null) > 0);
    }

    // ------------------------------------------------------------ 计划判定

    @Test
    void sameVersionNeedsNothing() {
        ModBootstrap.Plan plan = ModBootstrap.compare("2.0.0", mod("2.0.0", true));

        assertEquals(ModBootstrap.Kind.SAME, plan.kind());
        assertFalse(plan.needsUpgrade());
        assertTrue(plan.maySyncFiles());
    }

    @Test
    void serverNewerNeedsUpgrade() {
        ModBootstrap.Plan plan = ModBootstrap.compare("2.0.0", mod("2.0.1", true));

        assertEquals(ModBootstrap.Kind.SERVER_NEWER, plan.kind());
        assertTrue(plan.needsUpgrade());
        // 关键：换模组不该拦住这一轮同步——老客户端读得懂新清单（schema 一直是 2）
        assertTrue(plan.maySyncFiles(),
                "版本不一致时仍必须允许同步文件，否则玩家会被挡在门外，自举链反而断了");
    }

    @Test
    void everyKindAllowsSync() {
        // maySyncFiles 永远是 true：换模组是后台排队的事，不是进服的前置条件
        for (ModBootstrap.Kind kind : ModBootstrap.Kind.values()) {
            ModBootstrap.Plan plan = new ModBootstrap.Plan(kind, "2.0.0", mod("2.1.0", true));
            assertTrue(plan.maySyncFiles(), kind + " 也应该允许同步文件");
        }
    }

    @Test
    void serverOlderStillAllowsSync() {
        ModBootstrap.Plan plan = ModBootstrap.compare("2.0.1", mod("2.0.0", true));

        assertEquals(ModBootstrap.Kind.SERVER_OLDER, plan.kind());
        assertFalse(plan.needsUpgrade());
        assertTrue(plan.maySyncFiles());
    }

    @Test
    void unavailableServerMeansManualUpgrade() {
        ModBootstrap.Plan plan = ModBootstrap.compare("2.0.0", mod("2.0.1", false));

        assertEquals(ModBootstrap.Kind.UNAVAILABLE, plan.kind());
        assertFalse(plan.needsUpgrade());
        assertFalse(plan.needsManualUpgrade());
    }

    @Test
    void nullServerIsUnknown() {
        assertEquals(ModBootstrap.Kind.UNKNOWN, ModBootstrap.compare("2.0.0", null).kind());
    }

    @Test
    void unknownLocalVersionDoesNotBlockSync() {
        ModBootstrap.Plan plan = ModBootstrap.compare("", mod("2.0.1", true));

        assertEquals(ModBootstrap.Kind.UNKNOWN, plan.kind());
        assertTrue(plan.maySyncFiles());
    }

    @Test
    void serverNewerButNotDownloadableNeedsManualUpgrade() {
        ModBootstrap.ServerMod broken = new ModBootstrap.ServerMod("2.0.1", "not-a-hash", 1024,
                "", true, "");
        ModBootstrap.Plan plan = ModBootstrap.compare("2.0.0", broken);

        assertEquals(ModBootstrap.Kind.SERVER_NEWER, plan.kind());
        assertFalse(plan.needsUpgrade());
        assertTrue(plan.needsManualUpgrade());
        assertTrue(plan.maySyncFiles(), "换不了模组也要让玩家先正常同步");
    }

    // ------------------------------------------------------------ 响应解析

    @Test
    void parsesAvailableResponse() {
        String sha = "b".repeat(64);
        ModBootstrap.ServerMod parsed = ModBootstrap.ServerMod.parse(
                "{\"ok\":true,\"mod\":\"ftyupater\",\"schema\":2,\"modVersion\":\"2.0.1\","
                        + "\"available\":true,\"sha256\":\"" + sha + "\",\"size\":12345,"
                        + "\"download\":\"/api/v1/files/" + sha + "\"}");

        assertEquals("2.0.1", parsed.version());
        assertTrue(parsed.available());
        assertTrue(parsed.downloadable());
        assertEquals(sha, parsed.sha256());
        assertEquals(12345, parsed.size());
    }

    @Test
    void parsesUnavailableResponse() {
        ModBootstrap.ServerMod parsed = ModBootstrap.ServerMod.parse(
                "{\"ok\":true,\"modVersion\":\"2.0.0\",\"available\":false,"
                        + "\"reason\":\"服务端没有可下载的模组 jar（开发环境运行）\"}");

        assertFalse(parsed.available());
        assertFalse(parsed.downloadable());
        assertTrue(parsed.reason().contains("开发环境"));
    }

    @Test
    void missingFieldsDoNotExplode() {
        // 这条接口只能加字段、不能改字段；旧客户端读到新响应也要照常工作
        ModBootstrap.ServerMod parsed = ModBootstrap.ServerMod.parse("{\"ok\":true}");

        assertEquals("", parsed.version());
        assertFalse(parsed.available());
        assertFalse(parsed.downloadable());
    }

    @Test
    void unknownFieldsAreIgnored() {
        ModBootstrap.ServerMod parsed = ModBootstrap.ServerMod.parse(
                "{\"ok\":true,\"modVersion\":\"3.0.0\",\"available\":true,"
                        + "\"sha256\":\"" + "c".repeat(64) + "\",\"size\":1,"
                        + "\"download\":\"/api/v1/files/x\",\"futureField\":\"whatever\"}");

        assertEquals("3.0.0", parsed.version());
        assertTrue(parsed.downloadable());
    }

    @Test
    void nonObjectJsonIsRejected() {
        assertThrows(RuntimeException.class, () -> ModBootstrap.ServerMod.parse("[]"));
    }

    // ------------------------------------------------------------ 文案

    @Test
    void describeNeverNull() {
        for (ModBootstrap.Kind kind : ModBootstrap.Kind.values()) {
            ModBootstrap.Plan plan = new ModBootstrap.Plan(kind, "2.0.0", mod("2.0.1", true));
            String text = plan.describe();
            assertTrue(text != null && !text.isBlank(), "kind " + kind + " 的文案为空");
        }
    }

    @Test
    void planRejectsNullKind() {
        assertThrows(IllegalArgumentException.class,
                () -> new ModBootstrap.Plan(null, "2.0.0", null));
    }
}

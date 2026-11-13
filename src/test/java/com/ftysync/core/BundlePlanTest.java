package com.ftysync.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BundlePlanTest {

    private static PackEntry entry(String path, long size) {
        String sha = Hash.sha256(path.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new PackEntry(path, sha, size, PackEntry.Origin.CLIENTPACK, PackEntry.Role.OPTIONAL);
    }

    @Test
    void emptyInputGivesNoGroups() {
        assertTrue(BundlePlan.plan(List.of()).isEmpty());
        assertTrue(BundlePlan.plan(null).isEmpty());
    }

    @Test
    void singleFileIsNotWorthBundling() {
        assertTrue(BundlePlan.plan(List.of(entry("a.txt", 10))).isEmpty());
    }

    @Test
    void twoSmallFilesFormOneGroup() {
        List<BundlePlan.Group> groups = BundlePlan.plan(List.of(entry("a.txt", 10), entry("b.txt", 20)));

        assertEquals(1, groups.size());
        assertEquals(2, groups.get(0).members().size());
        assertEquals(30, groups.get(0).bytes());
    }

    @Test
    void largeFilesAreExcluded() {
        long big = BundlePlan.SMALL_MAX_BYTES + 1;
        List<BundlePlan.Group> groups = BundlePlan.plan(List.of(
                entry("a.txt", 10), entry("b.txt", 20), entry("big.bin", big)));

        assertEquals(1, groups.size());
        assertEquals(2, groups.get(0).members().size());
        for (PackEntry member : groups.get(0).members()) {
            assertTrue(member.size() <= BundlePlan.SMALL_MAX_BYTES);
        }
    }

    @Test
    void exactlyAtThresholdIsStillBundled() {
        List<BundlePlan.Group> groups = BundlePlan.plan(List.of(
                entry("a.txt", BundlePlan.SMALL_MAX_BYTES),
                entry("b.txt", BundlePlan.SMALL_MAX_BYTES)));

        assertEquals(1, groups.size());
        assertEquals(2, groups.get(0).members().size());
    }

    @Test
    void splitsWhenByteTargetIsReached() {
        // 每份 200 KB（必须 ≤ SMALL_MAX_BYTES，否则根本进不了包），凑到 8 MB 就切组
        long each = 200L * 1024;
        List<PackEntry> entries = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            entries.add(entry("f" + i + ".bin", each));
        }

        List<BundlePlan.Group> groups = BundlePlan.plan(entries);

        assertEquals(3, groups.size(), "100 个 200 KB 文件约 20 MB，按 8 MB 切组应为 3 组");
        int total = 0;
        for (int i = 0; i < groups.size(); i++) {
            BundlePlan.Group group = groups.get(i);
            total += group.members().size();
            assertTrue(group.members().size() <= BundlePlan.MAX_MEMBERS);
            if (i < groups.size() - 1) {
                assertTrue(group.bytes() >= BundlePlan.TARGET_BUNDLE_BYTES,
                        "除最后一组外，每组都应凑到目标字节数");
            }
        }
        assertEquals(100, total, "所有文件都必须落在某一组里，不能丢");
    }

    @Test
    void splitsWhenMemberLimitIsReached() {
        List<PackEntry> entries = new ArrayList<>();
        for (int i = 0; i < BundlePlan.MAX_MEMBERS + 5; i++) {
            entries.add(entry("f" + i + ".txt", 1));
        }

        List<BundlePlan.Group> groups = BundlePlan.plan(entries);

        assertEquals(2, groups.size());
        assertEquals(BundlePlan.MAX_MEMBERS, groups.get(0).members().size());
        assertEquals(5, groups.get(1).members().size());
    }

    @Test
    void leftoverSingleFileIsDropped() {
        // 成员上限 + 1 个文件：最后一组只剩 1 个，不成组
        List<PackEntry> entries = new ArrayList<>();
        for (int i = 0; i < BundlePlan.MAX_MEMBERS + 1; i++) {
            entries.add(entry("f" + i + ".txt", 1));
        }

        List<BundlePlan.Group> groups = BundlePlan.plan(entries);

        assertEquals(1, groups.size());
        assertEquals(BundlePlan.MAX_MEMBERS, groups.get(0).members().size());
    }

    @Test
    void groupingIsIndependentOfInputOrder() {
        List<PackEntry> entries = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            entries.add(entry("f" + i + ".txt", 10));
        }
        List<PackEntry> reversed = new ArrayList<>(entries);
        java.util.Collections.reverse(reversed);

        List<BundlePlan.Group> a = BundlePlan.plan(entries);
        List<BundlePlan.Group> b = BundlePlan.plan(reversed);

        assertEquals(a.size(), b.size());
        for (int i = 0; i < a.size(); i++) {
            List<String> pa = a.get(i).members().stream().map(PackEntry::path).toList();
            List<String> pb = b.get(i).members().stream().map(PackEntry::path).toList();
            assertEquals(pa, pb, "两端必须算出同样的分组，否则对账会失败");
        }
    }

    @Test
    void membersAreSortedByPath() {
        List<BundlePlan.Group> groups = BundlePlan.plan(List.of(
                entry("z.txt", 1), entry("a.txt", 1), entry("m.txt", 1)));

        List<String> paths = groups.get(0).members().stream().map(PackEntry::path).toList();
        assertEquals(List.of("a.txt", "m.txt", "z.txt"), paths);
    }

    @Test
    void nullEntriesAreSkipped() {
        List<PackEntry> entries = new ArrayList<>();
        entries.add(entry("a.txt", 1));
        entries.add(null);
        entries.add(entry("b.txt", 1));

        List<BundlePlan.Group> groups = BundlePlan.plan(entries);

        assertEquals(1, groups.size());
        assertEquals(2, groups.get(0).members().size());
    }

    @Test
    void groupRejectsNullMembersList() {
        BundlePlan.Group group = new BundlePlan.Group(null);

        assertTrue(group.members().isEmpty());
        assertEquals(0, group.bytes());
    }
}

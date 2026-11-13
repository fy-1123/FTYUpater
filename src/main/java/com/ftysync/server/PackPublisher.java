package com.ftysync.server;

import com.ftysync.core.BundleFormat;
import com.ftysync.core.BundlePlan;
import com.ftysync.core.BundleRef;
import com.ftysync.core.Hash;
import com.ftysync.core.PackEntry;
import com.ftysync.core.PackManifest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 扫描 → 存储对象 → 生成新代际 → 追加 journal。
 *
 * <p>内容不变则不新开代际（代际 ID 由时间 + 内容摘要组成）；内容变化时 parent 指向上一代，
 * 并清理超出保留数量的旧代际目录（journal 只追加，历史记录不丢）。</p>
 */
public final class PackPublisher {

    private static final DateTimeFormatter GENERATION_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    /** 发布结果。 */
    public record PublishResult(PackManifest manifest, boolean newGeneration) {
    }

    private final ContentScanner scanner;
    private final ContentStore store;
    private final GenerationStore generations;
    private final GenerationJournal journal;
    private final String packId;
    private final String minecraft;
    private final String loader;
    private final int retainGenerations;

    public PackPublisher(ContentScanner scanner, ContentStore store, GenerationStore generations,
                         GenerationJournal journal, String packId, String minecraft, String loader,
                         int retainGenerations) {
        this.scanner = scanner;
        this.store = store;
        this.generations = generations;
        this.journal = journal;
        this.packId = packId;
        this.minecraft = minecraft;
        this.loader = loader;
        this.retainGenerations = Math.max(1, retainGenerations);
    }

    public PublishResult publish() throws IOException {
        List<ScannedFile> scanned = scanner.scan();
        String contentHash = contentHash(scanned);

        Optional<GenerationJournal.Entry> head = journal.head();
        if (head.isPresent() && contentHash.equals(head.get().contentHash())) {
            PackManifest current = readManifest(head.get().generation());
            if (current != null) {
                return new PublishResult(current, false);
            }
            // 清单文件缺失/损坏：走重建流程，生成新代际
        }

        for (ScannedFile file : scanned) {
            store.put(file.source(), file.sha256());
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String parent = head.map(GenerationJournal.Entry::generation).orElse(null);
        String generation = GENERATION_TIME.format(now) + "-" + contentHash.substring(0, 8);
        String createdAt = DateTimeFormatter.ISO_INSTANT.format(now);
        List<PackEntry> entries = scanned.stream().map(ScannedFile::toEntry).toList();
        List<BundleRef> bundles = buildBundles(entries, scanned);
        PackManifest manifest = new PackManifest(packId, generation, parent, createdAt,
                minecraft, loader, entries, bundles);

        // 先写清单再写 journal：/pack 永远不会指向不存在的清单
        generations.writeManifest(generation, manifest.toJson());
        journal.append(new GenerationJournal.Entry(generation, parent, contentHash, createdAt, entries.size()));
        prune(journal.entries());
        return new PublishResult(manifest, true);
    }

    /**
     * 按 {@link BundlePlan} 的确定性规则把小文件打成若干归档，写进对象存储。
     *
     * <p>只把「这个代际真正会用到」的文件打进包：成员取自 {@code entries}，
     * 客户端自己也用同一套规则分组，两边算出的成员集合一致。</p>
     *
     * <p>打包失败不拦发布——归档只是提速手段，逐文件下载那条路永远在。</p>
     */
    private List<BundleRef> buildBundles(List<PackEntry> entries, List<ScannedFile> scanned) {
        Map<String, Path> sources = scanned.stream()
                .collect(Collectors.toMap(ScannedFile::sha256, ScannedFile::source, (a, b) -> a));
        List<BundleRef> refs = new ArrayList<>();
        for (BundlePlan.Group group : BundlePlan.plan(entries)) {
            List<BundleFormat.Member> members = new ArrayList<>(group.members().size());
            boolean complete = true;
            for (PackEntry entry : group.members()) {
                Path source = sources.get(entry.sha256());
                if (source == null) {
                    // 同一 sha 对应多个路径时 sources 只留一个，缺了说明扫描结果不自洽，跳过这组
                    complete = false;
                    break;
                }
                members.add(new BundleFormat.Member(entry.sha256(), source));
            }
            if (!complete) {
                continue;
            }
            try {
                byte[] data = BundleFormat.build(members);
                String sha = Hash.sha256(data);
                store.putBytes(data, sha);
                refs.add(new BundleRef(sha, data.length, members.size()));
            } catch (IOException | RuntimeException e) {
                // 归档只是优化；失败就让客户端退回逐文件下载
            }
        }
        return List.copyOf(refs);
    }

    private PackManifest readManifest(String generation) {
        try {
            return generations.readManifest(generation)
                    .map(PackManifest::parse)
                    .orElse(null);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void prune(List<GenerationJournal.Entry> entries) {
        int keepFrom = Math.max(0, entries.size() - retainGenerations);
        for (int i = 0; i < keepFrom; i++) {
            try {
                generations.delete(entries.get(i).generation());
            } catch (IOException ignored) {
                // 清理失败不影响发布；下次发布会再试
            }
        }
    }

    /** 内容摘要：路径 + 哈希 + 大小 + 来源 + 角色，排序后 SHA256。 */
    static String contentHash(List<ScannedFile> files) {
        StringBuilder canonical = new StringBuilder();
        for (ScannedFile file : files) {
            canonical.append(file.path()).append('\t')
                    .append(file.sha256()).append('\t')
                    .append(file.size()).append('\t')
                    .append(file.origin().name()).append('\t')
                    .append(file.role().name()).append('\n');
        }
        return Hash.sha256(canonical.toString().getBytes(StandardCharsets.UTF_8));
    }
}

package com.ftysync.client;

import com.ftysync.core.BundleFormat;
import com.ftysync.core.BundlePlan;
import com.ftysync.core.BundleRef;
import com.ftysync.core.DiffResult;
import com.ftysync.core.Hash;
import com.ftysync.core.LocalState;
import com.ftysync.core.PackEntry;
import com.ftysync.core.PackManifest;
import com.ftysync.core.StateStore;
import com.ftysync.core.SyncAction;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 客户端同步引擎：按同步计划「下载 → 校验 → 暂存 → 应用」，并更新 state.json / pending.json。
 * 下载并发 16，每个文件最多尝试 3 次；哈希不符视为失败，绝不把未校验的文件放到目标位置。
 *
 * <p>并发为什么是 16：小文件（整合包里的 config / 枪包 / 资源包）单个只有几 KB，
 * 耗时几乎全是往返延迟而不是带宽。实测对真实服务器：并发 4 → 36 文件/秒，
 * 并发 16 → 132 文件/秒（3.7 倍），并发 32 → 143 文件/秒（已饱和）。取 16 是拐点，
 * 再高只增加服务器与隧道的压力、几乎不提速。</p>
 */
public final class SyncEngine {
    private static final int CONCURRENCY = 16;
    private static final int MAX_ATTEMPTS = 3;
    private static final long DISK_MARGIN = 64L * 1024 * 1024;

    private final String baseUrl;
    private final Path gameDir;
    private final StateStore stateStore;
    private final HttpClient httpClient;

    public SyncEngine(String baseUrl, Path gameDir, StateStore stateStore) {
        String normalized = baseUrl == null ? "" : baseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        this.baseUrl = normalized;
        this.gameDir = gameDir;
        this.stateStore = stateStore == null ? new StateStore(new SyncPaths(gameDir).stateFile()) : stateStore;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public SyncReport sync(PackManifest manifest, DiffResult diff) {
        Objects.requireNonNull(manifest, "manifest");
        String generation = manifest.generation();
        SyncPaths paths = new SyncPaths(gameDir);
        List<String> installed = new ArrayList<>();
        List<String> updated = new ArrayList<>();
        List<String> deleted = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        List<PendingOp> pending = new ArrayList<>();

        List<SyncAction> downloadActions = diff == null ? List.of() : diff.actions().stream()
                .filter(SyncEngine::needsDownload)
                .toList();

        long needed = 0;
        for (SyncAction action : downloadActions) {
            needed += manifest.entry(action.path()).map(PackEntry::size).orElse(0L);
        }
        try {
            long usable = Files.getFileStore(gameDir).getUsableSpace();
            if (usable < needed + DISK_MARGIN) {
                String message = "磁盘空间不足：需要约 " + needed + " 字节，剩余 " + usable + " 字节";
                errors.add(message);
                for (SyncAction action : downloadActions) {
                    failed.add(action.path());
                    errors.add(action.path() + ": " + message);
                }
                return new SyncReport(generation, installed, updated, deleted, pending, failed, errors);
            }
        } catch (IOException e) {
            errors.add("无法检查磁盘空间: " + describe(e));
        }

        Path stagingDir = paths.stagingDir(generation);
        deleteTree(stagingDir);
        try {
            Files.createDirectories(stagingDir);
        } catch (IOException e) {
            String message = "无法创建暂存目录: " + describe(e);
            errors.add(message);
            for (SyncAction action : downloadActions) {
                failed.add(action.path());
            }
            return new SyncReport(generation, installed, updated, deleted, pending, failed, errors);
        }

        Map<String, Path> staged = new ConcurrentHashMap<>();
        Map<String, String> downloadErrors = new ConcurrentHashMap<>();
        Set<String> shas = new LinkedHashSet<>();
        for (SyncAction action : downloadActions) {
            shas.add(action.toSha256());
        }
        downloadBundles(manifest, downloadActions, stagingDir, staged, errors);
        shas.removeAll(staged.keySet());
        downloadAll(shas, stagingDir, staged, downloadErrors, errors);

        for (SyncAction action : downloadActions) {
            String error = downloadErrors.get(action.toSha256());
            if (error != null) {
                failed.add(action.path());
                errors.add(action.path() + ": " + error);
            }
        }

        List<SyncAction> applicable = new ArrayList<>();
        if (diff != null) {
            for (SyncAction action : diff.actions()) {
                if (!needsDownload(action) || staged.containsKey(action.toSha256())) {
                    applicable.add(action);
                }
            }
        }
        ApplyService.ApplyResult appliedResult = new ApplyService(gameDir, LockProbe.moveProbe())
                .apply(generation, new DiffResult(applicable), staged);
        failed.addAll(appliedResult.failed());
        errors.addAll(appliedResult.errors());
        pending.addAll(appliedResult.pending());
        deleted.addAll(appliedResult.deleted());

        Set<String> updatedPaths = new HashSet<>();
        for (SyncAction action : downloadActions) {
            if (action.action() == SyncAction.Action.UPDATE) {
                updatedPaths.add(action.path());
            }
        }
        LocalState state = stateStore.load();
        for (String path : appliedResult.applied()) {
            if (updatedPaths.contains(path)) {
                updated.add(path);
            } else {
                installed.add(path);
            }
            manifest.entry(path).ifPresent(entry -> state.markInstalled(path, entry.sha256(), entry.size()));
        }
        for (String path : appliedResult.deleted()) {
            state.removeInstalled(path);
        }
        state.advanceGeneration(generation);
        state.setLastSync(Instant.now().toString());
        try {
            stateStore.save(state);
        } catch (RuntimeException e) {
            errors.add("保存 state.json 失败: " + describe(e));
        }

        if (!pending.isEmpty()) {
            try {
                new PendingQueue(paths.pendingFile()).append(pending);
            } catch (RuntimeException e) {
                errors.add("保存 pending.json 失败: " + describe(e));
            }
        } else {
            deleteTree(stagingDir);
        }
        appendLog(paths, generation, installed.size(), updated.size(), deleted.size(), pending.size(), failed.size());
        return new SyncReport(generation, installed, updated, deleted, pending, failed, errors);
    }

    /**
     * 先把能凑进 bundle 的小文件一次取回，再拆包落到暂存目录。
     *
     * <p>三条「失败就退回逐文件下载」的保险：</p>
     * <ol>
     *   <li>清单里没有 {@code bundles}（老服务端，或者文件都很大）；</li>
     *   <li>本地算出的分组与服务端给的 {@code count} 对不上（说明两端规则不一致）；</li>
     *   <li>某个 bundle 下载失败或拆包出错——只把这一组退回逐文件，其他组照常。</li>
     * </ol>
     *
     * <p>拆包后逐个校验 SHA256：归档本身校验过，但拆出来的字节仍然要自己验一遍，
     * 否则归档格式有 bug 时会把坏文件写进游戏目录。</p>
     */
    private void downloadBundles(PackManifest manifest, List<SyncAction> downloadActions, Path stagingDir,
                                 Map<String, Path> staged, List<String> errors) {
        List<BundleRef> refs = manifest.bundles();
        if (refs.isEmpty()) {
            return;
        }
        Set<String> wanted = new LinkedHashSet<>();
        for (SyncAction action : downloadActions) {
            wanted.add(action.toSha256());
        }
        if (wanted.isEmpty()) {
            return;
        }

        // 用与服务器相同的规则重算分组，只保留「这次真的需要下载」的组
        List<BundlePlan.Group> groups = BundlePlan.plan(manifest.entries().values());
        if (groups.size() != refs.size()) {
            // 规则对不上：不冒险，全部走逐文件
            return;
        }

        Path bundleDir = stagingDir.resolve("bundles");
        try {
            Files.createDirectories(bundleDir);
        } catch (IOException e) {
            errors.add("无法创建 bundle 暂存目录: " + describe(e));
            return;
        }

        for (int i = 0; i < groups.size(); i++) {
            BundlePlan.Group group = groups.get(i);
            BundleRef ref = refs.get(i);
            if (ref.count() != group.members().size()) {
                // 数量不一致：这组退回逐文件
                continue;
            }
            boolean needed = false;
            for (PackEntry entry : group.members()) {
                if (wanted.contains(entry.sha256())) {
                    needed = true;
                    break;
                }
            }
            if (!needed) {
                continue;
            }
            try {
                unpackBundle(ref, group, bundleDir, stagingDir, staged);
            } catch (Exception e) {
                // 这组退回逐文件下载：不把错误往上抛，也不要污染 errors
                // （逐文件下载成功的话，玩家不该看到「bundle 失败」这种内部细节）
            }
        }
    }

    private void unpackBundle(BundleRef ref, BundlePlan.Group group, Path bundleDir, Path stagingDir,
                              Map<String, Path> staged) throws Exception {
        Path archive = bundleDir.resolve(ref.sha256());
        if (!Files.isRegularFile(archive) || !Hash.sha256(archive).equals(ref.sha256())) {
            downloadTo(ref.sha256(), archive);
        }
        byte[] data = Files.readAllBytes(archive);
        List<BundleFormat.IndexEntry> index = BundleFormat.readIndex(data);
        if (index.size() != group.members().size()) {
            throw new IOException("bundle 成员数与清单不符");
        }
        Map<String, BundleFormat.IndexEntry> bySha = new java.util.HashMap<>();
        for (BundleFormat.IndexEntry entry : index) {
            bySha.put(entry.sha256(), entry);
        }
        for (PackEntry member : group.members()) {
            BundleFormat.IndexEntry entry = bySha.get(member.sha256());
            if (entry == null) {
                throw new IOException("bundle 里缺少 " + member.sha256());
            }
            byte[] content = BundleFormat.slice(data, entry);
            String actual = Hash.sha256(content);
            if (!actual.equals(member.sha256())) {
                throw new IOException("bundle 内容哈希不符：期望 " + member.sha256() + "，实际 " + actual);
            }
            Path target = stagingDir.resolve(member.sha256());
            Files.write(target, content);
            staged.put(member.sha256(), target);
        }
    }

    /** 下载单个对象到指定路径（bundle 归档用；与逐文件下载同一套重试逻辑）。 */
    private void downloadTo(String sha, Path target) throws Exception {
        Exception last = null;
        Path part = target.resolveSibling(target.getFileName() + ".part");
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                Files.deleteIfExists(part);
                HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/files/" + sha))
                        .timeout(Duration.ofSeconds(30))
                        .GET()
                        .build();
                HttpResponse<Path> response = httpClient.send(request, HttpResponse.BodyHandlers.ofFile(part));
                if (response.statusCode() != 200) {
                    throw new IOException("HTTP " + response.statusCode());
                }
                String actual = Hash.sha256(part);
                if (!actual.equals(sha)) {
                    throw new IOException("哈希不符：期望 " + sha + "，实际 " + actual);
                }
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (Exception e) {
                last = e;
                Files.deleteIfExists(part);
                Thread.sleep(100L * attempt);
            }
        }
        throw new IOException("下载失败: " + (last == null ? "未知" : describe(last)), last);
    }

    private void downloadAll(Set<String> shas, Path stagingDir, Map<String, Path> staged,
                             Map<String, String> downloadErrors, List<String> errors) {
        if (shas.isEmpty()) {
            return;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(CONCURRENCY, shas.size()), runnable -> {
            Thread thread = new Thread(runnable, "ftyupater-download");
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (String sha : shas) {
                futures.add(pool.submit(() -> {
                    try {
                        staged.put(sha, download(sha, stagingDir));
                    } catch (Exception e) {
                        downloadErrors.put(sha, describe(e));
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            errors.add("同步被中断");
        } catch (ExecutionException e) {
            errors.add("下载线程异常: " + describe(e));
        } finally {
            pool.shutdownNow();
        }
    }

    private Path download(String sha, Path stagingDir) throws Exception {
        Path target = stagingDir.resolve(sha);
        Path part = stagingDir.resolve(sha + ".part");
        Exception last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                Files.deleteIfExists(part);
                HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/files/" + sha))
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build();
                HttpResponse<Path> response = httpClient.send(request, HttpResponse.BodyHandlers.ofFile(part));
                if (response.statusCode() != 200) {
                    throw new IOException("HTTP " + response.statusCode());
                }
                String actual = Hash.sha256(part);
                if (!actual.equals(sha)) {
                    throw new IOException("哈希不符：期望 " + sha + "，实际 " + actual);
                }
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                return target;
            } catch (Exception e) {
                last = e;
                Files.deleteIfExists(part);
                Thread.sleep(100L * attempt);
            }
        }
        throw new IOException("下载失败: " + (last == null ? "未知" : describe(last)), last);
    }

    private static boolean needsDownload(SyncAction action) {
        return switch (action.action()) {
            case INSTALL_REQUIRED, INSTALL_OPTIONAL, UPDATE -> true;
            default -> false;
        };
    }

    private static void deleteTree(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 尽力清理
                }
            });
        } catch (IOException ignored) {
            // 尽力清理
        }
    }

    private static void appendLog(SyncPaths paths, String generation, int installed, int updated,
                                  int deleted, int pending, int failed) {
        try {
            Path file = paths.logFile();
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            String line = "[" + Instant.now() + "] generation=" + generation
                    + " installed=" + installed
                    + " updated=" + updated
                    + " deleted=" + deleted
                    + " pending=" + pending
                    + " failed=" + failed
                    + System.lineSeparator();
            Files.writeString(file, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // 日志失败不影响同步
        }
    }

    private static String describe(Throwable e) {
        if (e == null) {
            return "未知错误";
        }
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    public record SyncReport(String generation,
                             List<String> installed,
                             List<String> updated,
                             List<String> deleted,
                             List<PendingOp> pending,
                             List<String> failed,
                             List<String> errors) {
        public SyncReport {
            installed = installed == null ? List.of() : List.copyOf(installed);
            updated = updated == null ? List.of() : List.copyOf(updated);
            deleted = deleted == null ? List.of() : List.copyOf(deleted);
            pending = pending == null ? List.of() : List.copyOf(pending);
            failed = failed == null ? List.of() : List.copyOf(failed);
            errors = errors == null ? List.of() : List.copyOf(errors);
        }

        public boolean requiresRestart() {
            return !pending.isEmpty();
        }

        public boolean ok() {
            return failed.isEmpty();
        }
    }
}

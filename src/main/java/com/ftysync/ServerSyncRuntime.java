package com.ftysync;

import com.ftysync.core.Blacklist;
import com.ftysync.core.PublishReport;
import com.ftysync.server.ContentScanner;
import com.ftysync.server.ContentStore;
import com.ftysync.server.FilePackRepository;
import com.ftysync.server.GenerationJournal;
import com.ftysync.server.GenerationStore;
import com.ftysync.server.HttpSyncServer;
import com.ftysync.server.PackPublisher;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * 把 v2 发布管线接在 Forge 服务端生命周期上。
 *
 * <p>服务器启动 → 起 {@code /api/v1} HTTP 服务；内容更新由管理员指令
 * {@code /ftyupater publish} 手动触发（2.1.1 起不再周期扫描）；服务器停止 → 全部关闭。</p>
 *
 * <p>为什么改成手动：自动扫描在大整合包上代价很高——上万文件一轮全量哈希要几十秒，
 * 而服主真正换包的时刻屈指可数。与其每 10 秒空转一次，不如让服主在「我已经放好文件了」
 * 这个明确时刻按一下，顺便还能立刻看到这次到底发布了什么。</p>
 *
 * <p>HTTP 只读磁盘上的 journal/generations/objects，不持有扫描结果，因此发布线程与请求线程
 * 之间不需要额外同步。</p>
 */
public final class ServerSyncRuntime {

    /** 状态目录，相对服务器根目录；客户端状态在 {@code ftyupater/} 根下，服务端单独放子目录避免混淆。 */
    private static final String STORE_SUBDIR = "ftyupater/server";

    private static HttpSyncServer http;
    private static ExecutorService publishExecutor;
    private static PackPublisher publisher;
    private static Path storeDir;
    private static volatile boolean running;
    private static com.ftysync.core.HashCache hashCache;

    /** 同一时刻只允许一轮发布：两轮并发扫描会互相覆盖对象存储与 journal。 */
    private static final AtomicBoolean PUBLISHING = new AtomicBoolean();

    private ServerSyncRuntime() {
    }

    public static synchronized void start() {
        stop();
        if (!ModConfig.SERVER.enabled.get()) {
            FTYUpater.LOGGER.info("FTYUpater v2 同步服务端已在配置中禁用（server.enabled=false）。");
            return;
        }
        try {
            Path gameDir = FMLPaths.GAMEDIR.get();
            Path clientpackDir = gameDir.resolve(ModConfig.SERVER.clientpackFolder.get());
            warnIfClientpackLooksWrong(clientpackDir);
            Blacklist blacklist = Blacklist.of(blacklistPatterns());
            storeDir = gameDir.resolve(STORE_SUBDIR);
            // 哈希缓存：整合包上万文件时，不缓存就要每轮重读全部内容。
            // 手动发布同样受益——服主连着按两次，第二次只比对 mtime/size 就能秒回。
            hashCache = new com.ftysync.core.HashCache(storeDir.resolve("hash-cache.json"));
            ContentScanner scanner = new ContentScanner(gameDir, clientpackDir, blacklist,
                    ownJarNames(gameDir), hashCache);

            ContentStore store = new ContentStore(storeDir);
            GenerationStore generations = new GenerationStore(storeDir);
            GenerationJournal journal = new GenerationJournal(storeDir.resolve("journal.jsonl"));
            int retain = ModConfig.SERVER.retainGenerations.get();
            publisher = new PackPublisher(scanner, store, generations, journal,
                    ModConfig.SERVER.packId.get(), minecraftVersion(), loaderVersion(), retain);
            FilePackRepository repository = new FilePackRepository(store, generations, journal, retain);

            int port = ModConfig.SERVER.httpPort.get();
            String bind = ModConfig.SERVER.bindAddress.get();
            http = new HttpSyncServer(port, bind, repository, modVersion());
            registerModArtifact(store);
            try {
                http.start();
            } catch (java.net.BindException e) {
                // 端口占用是最常见的启动失败原因，必须说清是哪个端口、怎么查、怎么改，
                // 否则只剩一行 BindException 栈，服主无从下手。
                FTYUpater.LOGGER.error(
                        "FTYUpater 同步服务无法监听 {}:{} —— 端口已被占用。"
                                + "\n  · 查占用者：netstat -ano | findstr :{}"
                                + "\n  · 换端口：config/ftyupater-server.toml 里的 server.httpPort"
                                + "\n  · 或关掉同步：server.enabled = false"
                                + "\n  游戏本身不受影响，只是客户端拉不到清单。",
                        bind, port, port);
                stop();
                return;
            }
            running = true;
            FTYUpater.LOGGER.info("FTYUpater v2 同步服务端已启动: {}（状态目录 {}）", httpUrl(), storeDir);
            if (ModConfig.SERVER.advertiseSyncSource.get()) {
                String advertised = ModConfig.SERVER.publicSyncUrl.get();
                if (advertised == null || advertised.isBlank()) {
                    advertised = com.ftysync.client.SyncAdvert.detectLocalUrl(http.port());
                    if (advertised == null) {
                        FTYUpater.LOGGER.warn(
                                "FTYUpater 无法自动探测局域网地址，请在 server.publicSyncUrl 里手动填写同步地址。");
                    }
                }
                com.ftysync.client.SyncAdvert.setSource(advertised);
            } else {
                com.ftysync.client.SyncAdvert.clear();
            }
        } catch (Exception e) {
            FTYUpater.LOGGER.error("FTYUpater v2 同步服务端启动失败（不影响游戏本身）", e);
            stop();
            return;
        }

        // 单线程：发布是磁盘密集型，并发没有意义，串行还能天然避免两轮扫描互相打架。
        publishExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "ftyupater-publisher");
            thread.setDaemon(true);
            return thread;
        });

        if (ModConfig.SERVER.publishOnStartup.get()) {
            // 启动时发布一次，保证新服务器开箱就有清单可拉；这不是「周期性检查」，
            // 只是让 /api/v1/pack 在服主还没敲指令前不至于空着。
            publishExecutor.submit(ServerSyncRuntime::publishNow);
        } else {
            FTYUpater.LOGGER.info(
                    "FTYUpater 未在启动时发布（publishOnStartup=false）。"
                            + "放好文件后用 /ftyupater publish 发布。");
        }
    }

    /**
     * 立即扫描并发布，阻塞直到完成。返回的结果可以直接拿去拼给服主的文案。
     *
     * <p>调用方应当从后台线程调（指令层已经这么做），不要占着服务器主线程等磁盘。</p>
     */
    public static PublishReport publishNow() {
        if (!PUBLISHING.compareAndSet(false, true)) {
            return PublishReport.failure("已有一轮发布在进行中，等它结束再试", 0);
        }
        long startedAt = System.nanoTime();
        try {
            PackPublisher current = publisher;
            if (current == null) {
                return PublishReport.failure("同步服务没有启动（server.enabled=false 或端口被占用）", elapsedMs(startedAt));
            }
            PackPublisher.PublishResult result = current.publish();
            saveHashCache();
            PublishReport report = PublishReport.success(
                    result.newGeneration(),
                    result.manifest().generation(),
                    result.manifest().size(),
                    result.manifest().bundles().size(),
                    elapsedMs(startedAt));
            FTYUpater.LOGGER.info("FTYUpater {}", report.oneLine());
            return report;
        } catch (IOException | RuntimeException e) {
            FTYUpater.LOGGER.warn("FTYUpater 扫描/发布失败: {}", e.toString());
            return PublishReport.failure(e.toString(), elapsedMs(startedAt));
        } finally {
            PUBLISHING.set(false);
        }
    }

    /** 后台发布，完成后把结果交给回调。回调运行在发布线程上，调用方自己切回主线程。 */
    public static void publishAsync(Consumer<PublishReport> callback) {
        ExecutorService executor = publishExecutor;
        if (executor == null || !running) {
            callback.accept(PublishReport.failure("同步服务没有启动（server.enabled=false 或端口被占用）", 0));
            return;
        }
        executor.submit(() -> {
            PublishReport report;
            try {
                report = publishNow();
            } catch (RuntimeException e) {
                report = PublishReport.failure(e.toString(), 0);
            }
            callback.accept(report);
        });
    }

    /** 是否正在发布中，给指令层判重用。 */
    public static boolean isPublishing() {
        return PUBLISHING.get();
    }

    private static long elapsedMs(long startedAtNanos) {
        return (System.nanoTime() - startedAtNanos) / 1_000_000L;
    }

    /**
     * 把「同步模组自身」的 jar 放进对象存储并登记到 HTTP 层，供 {@code /api/v1/mod} 提供下载。
     *
     * <p>这是自举通道：客户端模组版本与服务器不一致时，先用这条固定接口把新模组取回去，
     * 重启换成新版之后，才用新版自己的协议做真正的文件同步。旧客户端可能读不懂新清单，
     * 但它一定读得懂这条最简接口——所以这条接口的字段只能加、不能改。</p>
     *
     * <p>开发环境（classes 目录）没有 jar，登记不上就如实不提供，不要给客户端一个假地址。</p>
     */
    private static void registerModArtifact(com.ftysync.server.ContentStore store) {
        HttpSyncServer server = http;
        if (server == null) {
            return;
        }
        try {
            var source = ServerSyncRuntime.class.getProtectionDomain().getCodeSource();
            if (source == null) {
                return;
            }
            Path location = Path.of(source.getLocation().toURI());
            if (!Files.isRegularFile(location)) {
                return;
            }
            String version = modVersion();
            var artifact = com.ftysync.server.ModArtifact.fromJar(location, version);
            if (artifact.isEmpty()) {
                return;
            }
            com.ftysync.server.ModArtifact mod = artifact.get();
            store.put(location, mod.sha256());
            server.setModArtifact(mod);
            FTYUpater.LOGGER.info("FTYUpater 已开放自身下载：版本 {}，{} 字节（/api/v1/mod）",
                    mod.version(), mod.size());
        } catch (Exception e) {
            // 登记失败不该拦住同步服务：老客户端继续用老方式，只是无法自举升级
            FTYUpater.LOGGER.warn("FTYUpater 无法开放自身下载（客户端将无法自动升级模组）: {}", e.toString());
        }
    }

    /** 缓存落盘；失败只记警告——缓存丢了顶多下次重算，不该影响同步。 */
    private static void saveHashCache() {
        com.ftysync.core.HashCache cache = hashCache;
        if (cache == null) {
            return;
        }
        try {
            cache.save();
        } catch (RuntimeException e) {
            FTYUpater.LOGGER.warn("FTYUpater 哈希缓存保存失败（不影响同步，下次会重算）: {}", e.toString());
        }
    }

    public static synchronized void stop() {
        running = false;
        com.ftysync.client.SyncAdvert.clear();
        if (publishExecutor != null) {
            publishExecutor.shutdownNow();
            publishExecutor = null;
        }
        if (http != null) {
            http.stop();
            http = null;
        }
        saveHashCache();
        hashCache = null;
        publisher = null;
    }

    public static boolean isRunning() {
        return running;
    }

    /** 当前监听地址（0.0.0.0 显示为 127.0.0.1），未启动时返回占位文本。 */
    public static String httpUrl() {
        HttpSyncServer current = http;
        if (current == null) {
            return "(未启动)";
        }
        String bind = ModConfig.SERVER.bindAddress.get();
        if (bind == null || bind.isBlank() || "0.0.0.0".equals(bind)) {
            bind = "127.0.0.1";
        }
        return "http://" + bind + ":" + current.port() + "/api/v1";
    }

    /** 给 {@code /ftyupater status} 用的一句话现状。 */
    public static String statusLine() {
        if (!running) {
            return "同步服务未运行（server.enabled=false 或启动失败，详见服务器日志）。";
        }
        String publishing = isPublishing() ? "（正在发布中）" : "";
        return "同步服务运行中" + publishing + "：" + httpUrl()
                + "\n  · 发布由 /ftyupater publish 手动触发"
                + "\n  · 状态目录：" + storeDir;
    }

    /**
     * clientpackFolder 的语义是「这个目录本身不出现在客户端路径里」——它的内容直接映射到游戏根目录。
     * 所以把目录命名成 {@code .../mods} 或 {@code .../config} 是最容易犯的错：里面的文件会落到
     * 客户端游戏根目录，而不是 {@code mods/} 下。这里在启动时提醒一句，比让玩家自己去猜快得多。
     */
    private static void warnIfClientpackLooksWrong(Path clientpackDir) {
        Path name = clientpackDir.getFileName();
        if (name == null) {
            return;
        }
        String last = name.toString().toLowerCase(java.util.Locale.ROOT);
        if (!last.equals("mods") && !last.equals("config") && !last.equals("resourcepacks")
                && !last.equals("shaderpacks")) {
            return;
        }
        FTYUpater.LOGGER.warn(
                "FTYUpater clientpackFolder = \"{}\" 看起来有问题：这个目录的内容会直接映射到客户端"
                        + "游戏根目录，目录名本身不会成为路径的一部分。"
                        + "\n  照现在的配置，{}/x.jar 发布出去是 \"x.jar\"，客户端会把它丢在游戏根目录。"
                        + "\n  想让文件进客户端 mods/，应改成 clientpackFolder = \"clientpack\"，"
                        + "再把文件放在 clientpack/mods/ 下。",
                ModConfig.SERVER.clientpackFolder.get(), name);
    }

    private static List<String> blacklistPatterns() {
        List<String> patterns = new ArrayList<>();
        for (String pattern : ModConfig.SERVER.blacklist.get()) {
            patterns.add(pattern);
        }
        return patterns;
    }

    private static String modVersion() {
        return ModList.get().getModContainerById(FTYUpater.MODID)
                .map(container -> container.getModInfo().getVersion().toString())
                .orElse("dev");
    }

    private static String minecraftVersion() {
        return ModList.get().getModContainerById("minecraft")
                .map(container -> container.getModInfo().getVersion().toString())
                .orElse("1.20.1");
    }

    private static String loaderVersion() {
        return "forge-" + ModList.get().getModContainerById("forge")
                .map(container -> container.getModInfo().getVersion().toString())
                .orElse("unknown");
    }

    /**
     * 自身 jar 绝不发布。正式环境取本类所在 jar 的文件名；开发环境（classes 目录）没有 jar，
     * 则兜底排除 mods/ 下文件名以 ftyupater 开头的 jar，避免开发时把旧版自身发出去。
     */
    private static Set<String> ownJarNames(Path gameDir) {
        Set<String> names = new HashSet<>();
        try {
            var source = ServerSyncRuntime.class.getProtectionDomain().getCodeSource();
            if (source != null) {
                Path location = Path.of(source.getLocation().toURI());
                if (Files.isRegularFile(location)) {
                    names.add(location.getFileName().toString());
                }
            }
        } catch (Exception ignored) {
            // 取不到 code source 时只靠下面的兜底
        }
        Path mods = gameDir.resolve(ContentScanner.MODS_DIR);
        if (Files.isDirectory(mods)) {
            try (Stream<Path> stream = Files.list(mods)) {
                stream.filter(Files::isRegularFile)
                        .map(path -> path.getFileName().toString())
                        .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(FTYUpater.MODID))
                        .forEach(names::add);
            } catch (IOException ignored) {
                // 扫描失败时由 ContentScanner 自己再处理
            }
        }
        return names;
    }
}

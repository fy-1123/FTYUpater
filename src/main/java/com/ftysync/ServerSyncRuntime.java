package com.ftysync;

import com.ftysync.core.Addresses;
import com.ftysync.core.BindFailure;
import com.ftysync.core.Blacklist;
import com.ftysync.core.PublishReport;
import com.ftysync.core.ReloadReport;
import com.ftysync.core.ServerConfigSnapshot;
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

    /**
     * 上一次「实际生效」的配置快照。
     *
     * <p>Forge 自己盯着配置文件，{@code ModConfig} 里的值随时是最新的；我们真正需要知道的是
     * 「当前跑着的这套运行时是按哪份配置建的」。没有这个对照，就没法判断一次 reload
     * 到底该不该断服务重来。</p>
     */
    private static volatile ServerConfigSnapshot activeConfig;

    /** 最近一次启动失败的原因（给 /ftyupater status 显示），成功启动时清空。 */
    private static volatile String lastFailure = "";

    /**
     * 服务器是否正在运行（从 {@code ServerStartingEvent} 到 {@code ServerStoppingEvent}）。
     *
     * <p>这个标志与 {@link #running} 不同：{@code running} 说的是「同步服务起来了没有」，
     * 它可能是 false（配置禁用、端口被占）；而这里说的是「现在是不是一个真在跑的服务器」。
     * 配置文件热重载要靠它判断该不该动手——{@code ftyupater-server.toml} 注册成 COMMON 类型，
     * 客户端也会加载它，单机客户端改了这个文件同样会触发 Reloading 事件。
     * 没有这道闸，玩家在自己电脑上改一行配置就会莫名其妙起一个 HTTP 服务。</p>
     */
    private static volatile boolean serverActive;

    private ServerSyncRuntime() {
    }

    public static synchronized void start() {
        stop();
        serverActive = true;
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
            } catch (java.io.IOException | RuntimeException e) {
                // 监听失败的原因不止「端口被占用」一种，而且修法各不相同：
                // 地址不属于本机要改 bindAddress，端口太小要换端口，主机名解析不出来要改写法。
                // 只报一句 BindException 栈，服主根本无从下手。
                BindFailure failure = BindFailure.classify(bind, port, e);
                FTYUpater.LOGGER.error(
                        "FTYUpater 同步服务启动失败：{}\n  （游戏本身不受影响，只是客户端拉不到清单。）",
                        failure.describe());
                lastFailure = failure.summary();
                stop();
                return;
            }
            running = true;
            lastFailure = "";
            activeConfig = ServerConfigSnapshot.capture();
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
                if (advertised != null && !com.ftysync.client.SyncAdvert.setSource(advertised)) {
                    // 静默降级最坑：服主以为广告发出去了，客户端却都只看到「没有同步地址」
                    FTYUpater.LOGGER.warn(
                            "FTYUpater 对外公布的同步地址不可用（{}），客户端将看不到同步源。"
                                    + "\n  请检查 server.publicSyncUrl。IPv6 地址要写成 http://[地址]:端口。",
                            com.ftysync.client.SyncAdvert.lastRejection());
                }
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

    /**
     * 按当前配置文件重建运行时。这是「手动热重载」的落点。
     *
     * <p>为什么不能只让 Forge 重新读值就完事：Forge 确实盯着配置文件，{@code ModConfig}
     * 里的值也随时是最新的，但真正跑着的这套东西——HTTP 监听、扫描器、发布器——
     * 都是启动时按当时的配置建出来的对象。端口从 8081 改成 8082 之后，光把值读新没有用，
     * 老监听还在 8081 上；{@code clientpackFolder} 换了，扫描器还指着老目录。
     * 所以这里必须整段 {@link #stop()} 再 {@link #start()}。</p>
     *
     * <p>先比快照再动手：配置没变就不折腾。断一次服务意味着客户端在这一瞬间连不上，
     * 为了一个没改的键去做这件事毫无意义。</p>
     *
     * <p>会碰磁盘和网络，调用方应当从后台线程调。</p>
     */
    public static ReloadReport reloadNow() {
        ServerConfigSnapshot before = activeConfig;
        ServerConfigSnapshot after;
        try {
            after = ServerConfigSnapshot.capture();
        } catch (RuntimeException e) {
            // 配置值读不出来（文件正在被写坏、键类型不对）——这时候重启只会更糟
            return ReloadReport.failure("读取配置失败：" + e);
        }
        if (before != null && before.sameAs(after)) {
            return ReloadReport.unchanged(running);
        }
        java.util.List<String> changes = after.differences(before);
        try {
            start();
        } catch (RuntimeException e) {
            // start() 内部已经把失败原因写进 lastFailure 并停好了，这里只补一条给指令层的回报
            return ReloadReport.failure("重建同步服务失败：" + e);
        }
        if (!running) {
            String why = lastFailure.isEmpty() ? "同步服务没有起来，详见服务器日志。" : lastFailure;
            return ReloadReport.failure(why);
        }
        return ReloadReport.restarted(true, changes);
    }

    /** 后台重载，完成后把结果交给回调。回调运行在重载线程上，调用方自己切回主线程。 */
    /**
     * 后台重载，完成后把结果交给回调。回调运行在重载线程上，调用方自己切回主线程。
     *
     * <p>这里刻意<b>不用</b> {@code publishExecutor}：重载本身会调 {@link #start()}，
     * 而 {@code start()} 第一句就是 {@link #stop()}——它会把 {@code publishExecutor}
     * {@code shutdownNow()} 掉，也就是把正在跑这个任务的线程中断。在被打断的线程上
     * 继续做文件操作有踩 {@code ClosedByInterruptException} 的风险，所以每次重载都开一个
     * 独立的短命线程，跑完就关。重载是手动的、极少发生，这点开销无所谓。</p>
     */
    public static void reloadAsync(Consumer<ReloadReport> callback) {
        ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "ftyupater-reload");
            thread.setDaemon(true);
            return thread;
        });
        executor.submit(() -> {
            ReloadReport report;
            try {
                report = reloadNow();
            } catch (RuntimeException e) {
                report = ReloadReport.failure(e.toString());
            } finally {
                executor.shutdown();
            }
            callback.accept(report);
        });
    }

    /** 当前实际生效的配置快照；没起来时为 null。 */
    public static ServerConfigSnapshot activeConfig() {
        return activeConfig;
    }

    /**
     * 配置文件在磁盘上被改动后由 Forge 的事件调用。
     *
     * <p>这里要挡住三种不该动手的情况：</p>
     * <ol>
     *   <li>服务器根本没在跑（客户端也加载 COMMON 配置，玩家改自己的文件不该起服务）；</li>
     *   <li>正在发布中——重建会把 {@code publisher} 置空，正在跑的那一轮会炸在半路；</li>
     *   <li>配置内容其实没变（很多编辑器存盘会改 mtime，Forge 照样发事件）。</li>
     * </ol>
     *
     * <p>通过之后丢到后台线程重建，绝不占服务器主线程。</p>
     */
    public static void onServerConfigChanged() {
        if (!serverActive) {
            return;
        }
        if (PUBLISHING.get()) {
            FTYUpater.LOGGER.info(
                    "FTYUpater 检测到配置文件变化，但正在发布中，等这轮发布结束后请用 /ftyupater reload 重载。");
            return;
        }
        ServerConfigSnapshot before = activeConfig;
        ServerConfigSnapshot after;
        try {
            after = ServerConfigSnapshot.capture();
        } catch (RuntimeException e) {
            FTYUpater.LOGGER.warn("FTYUpater 配置文件变化后读取失败，保持原样: {}", e.toString());
            return;
        }
        if (before != null && before.sameAs(after)) {
            return;
        }
        java.util.List<String> changes = after.differences(before);
        FTYUpater.LOGGER.info("FTYUpater 检测到配置文件变化，正在重建同步服务：{}", String.join("；", changes));
        reloadAsync(report -> {
            if (report.ok()) {
                FTYUpater.LOGGER.info("FTYUpater 同步服务已按新配置重建：{}", report.oneLine());
            } else {
                FTYUpater.LOGGER.warn("FTYUpater 按新配置重建失败：{}", report.error());
            }
        });
    }

    /** 最近一次启动失败的原因；没有失败时是空串。 */
    public static String lastFailure() {
        return lastFailure;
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
        serverActive = false;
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
        activeConfig = null;
    }

    public static boolean isRunning() {
        return running;
    }

    /**
     * 当前监听地址（0.0.0.0 显示为 127.0.0.1），未启动时返回占位文本。
     *
     * <p>IPv6 地址必须加方括号再拼进 URL，否则 {@code http://::1:8081} 里的
     * {@code URI.getHost()} 会是 null——不会抛异常，但后续每个请求都莫名其妙地失败。</p>
     */
    public static String httpUrl() {
        HttpSyncServer current = http;
        if (current == null) {
            return "(未启动)";
        }
        String bind = Addresses.stripBrackets(ModConfig.SERVER.bindAddress.get());
        if (bind == null || bind.isBlank() || "0.0.0.0".equals(bind) || "::".equals(bind)) {
            bind = "127.0.0.1";
        }
        return Addresses.baseUrl(bind, current.port()) + "/api/v1";
    }

    /** 给 {@code /ftyupater status} 用的一句话现状。 */
    public static String statusLine() {
        if (!running) {
            String reason = lastFailure.isEmpty() ? "" : "\n  · 上次启动失败：" + lastFailure;
            return "同步服务未运行（server.enabled=false 或启动失败，详见服务器日志）。" + reason
                    + "\n  · 改完配置后可用 /ftyupater reload 重试";
        }
        String publishing = isPublishing() ? "（正在发布中）" : "";
        return "同步服务运行中" + publishing + "：" + httpUrl()
                + "\n  · 发布由 /ftyupater publish 手动触发"
                + "\n  · 改完配置用 /ftyupater reload 生效，不必重启服务器"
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

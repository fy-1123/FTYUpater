package com.ftysync.client;

import com.ftysync.core.Hash;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 自举（bootstrap）：把同步模组本身也对齐到服务器那一版。
 *
 * <p>为什么要有这条通道：清单协议是「同步模组」定义的。服务器换了新版、协议也变了的时候，
 * 旧客户端可能连清单都解析不了——它没法用「未来的协议」去下载「未来的自己」，这就死锁了。
 * 所以协议里留了一条字段永不变的最小接口 {@code GET /api/v1/mod}：只说「服务器上的模组是
 * 哪个版本、多大、sha 是什么、去哪儿下」。旧客户端一定读得懂这条，于是能把新模组取回去，
 * 退出游戏后由 {@code ApplyHelper} 换掉，下次启动就是新版，再用新协议做真正的同步。</p>
 *
 * <p><b>换模组不拦同步</b>：清单的 {@code schema} 保持为 2，新字段只加不改含义，
 * 所以老客户端读新清单、新客户端读老清单都能工作。版本不一致时这一轮照常同步文件，
 * 新模组只是被顺手排进 pending，等玩家退出游戏再换——玩家不会因为「模组旧了」而被挡在门外。</p>
 */
public final class ModBootstrap {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private ModBootstrap() {
    }

    /** 服务器上那个模组：版本、大小、哈希、下载地址。 */
    public record ServerMod(String version, String sha256, long size, String downloadPath,
                            boolean available, String reason) {

        public ServerMod {
            version = version == null ? "" : version.trim();
            downloadPath = downloadPath == null ? "" : downloadPath.trim();
            reason = reason == null ? "" : reason;
        }

        /** 能不能真的下载（有哈希、有地址）。 */
        public boolean downloadable() {
            return available && Hash.isSha256(sha256) && !downloadPath.isEmpty();
        }

        /**
         * 解析 {@code /api/v1/mod} 的响应。
         *
         * <p>这个接口的字段只能加不能改，所以解析要宽松：缺字段就当作「不可用」，
         * 而不是抛异常——旧客户端遇到新字段应当照常工作。</p>
         *
         * @throws IllegalArgumentException 响应不是合法 JSON 对象
         */
        public static ServerMod parse(String json) {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            String version = root.has("modVersion") ? root.get("modVersion").getAsString() : "";
            boolean available = root.has("available") && root.get("available").getAsBoolean();
            String sha = root.has("sha256") ? root.get("sha256").getAsString() : "";
            long size = root.has("size") ? root.get("size").getAsLong() : -1L;
            String download = root.has("download") ? root.get("download").getAsString() : "";
            String reason = root.has("reason") ? root.get("reason").getAsString() : "";
            return new ServerMod(version, sha, size, download, available, reason);
        }
    }

    /** 版本对比结论。 */
    public enum Kind {
        /** 两边版本一致，可以直接同步文件。 */
        SAME,
        /** 服务器版本更新——必须先升级模组。 */
        SERVER_NEWER,
        /** 本地版本比服务器新（玩家自己装了更新的版本）。 */
        SERVER_OLDER,
        /** 服务器没开放自身下载（开发环境），只能靠玩家手动换。 */
        UNAVAILABLE,
        /** 拿不到服务器版本信息。 */
        UNKNOWN
    }

    /** 自举计划。 */
    public record Plan(Kind kind, String localVersion, ServerMod server) {

        public Plan {
            if (kind == null) {
                throw new IllegalArgumentException("kind 不能为空");
            }
        }

        /** 需要把模组换成服务器那一版（服务器开放了下载，可以自动换）。 */
        public boolean needsUpgrade() {
            return kind == Kind.SERVER_NEWER && server != null && server.downloadable();
        }

        /** 版本不一致但没法自动升级（服务器没开放下载）。 */
        public boolean needsManualUpgrade() {
            return kind == Kind.SERVER_NEWER && (server == null || !server.downloadable());
        }

        /**
         * 本轮能不能照常同步文件。
         *
         * <p><b>永远是 true</b>：清单协议 schema 一直保持为 2，加字段不改含义，
         * 所以老客户端读得懂新清单、新客户端也读得懂老清单。换模组是「顺手排进
         * pending、退出后由 ApplyHelper 换上」的事，不该拦住玩家进服。</p>
         *
         * <p>这条方法保留着，是为了让调用处显式表达「我们确认过兼容性」，
         * 而不是让读者以为只是忘了判断。</p>
         */
        public boolean maySyncFiles() {
            return true;
        }

        /** 给玩家看的一句话。 */
        public String describe() {
            String mine = localVersion == null || localVersion.isBlank() ? "未知" : localVersion;
            String theirs = server == null || server.version().isBlank() ? "未知" : server.version();
            return switch (kind) {
                case SAME -> "同步模组版本一致（" + mine + "）";
                case SERVER_NEWER -> "服务器同步模组是 " + theirs + "，你的是 " + mine
                        + "。这次照常同步；新模组会在退出游戏后自动换上，下次启动就用新版。";
                case SERVER_OLDER -> "你的同步模组（" + mine + "）比服务器的（" + theirs + "）新";
                case UNAVAILABLE -> "服务器没有开放模组下载"
                        + (server != null && !server.reason().isBlank() ? "：" + server.reason() : "");
                case UNKNOWN -> "无法确认服务器的同步模组版本";
            };
        }
    }

    /**
     * 比对本地版本与服务器版本。
     *
     * @param localVersion 本地模组版本（如 {@code "2.0.0"}）
     * @param server       服务器登记的信息；null 表示拿不到
     */
    public static Plan compare(String localVersion, ServerMod server) {
        if (server == null || server.version().isBlank()) {
            return new Plan(Kind.UNKNOWN, localVersion, server);
        }
        if (!server.available()) {
            return new Plan(Kind.UNAVAILABLE, localVersion, server);
        }
        if (localVersion == null || localVersion.isBlank()) {
            // 不知道自己是谁，就别乱动；当作一致，至少还能试着同步文件
            return new Plan(Kind.UNKNOWN, localVersion, server);
        }
        int cmp = compareVersions(localVersion, server.version());
        Kind kind = cmp == 0 ? Kind.SAME : (cmp < 0 ? Kind.SERVER_NEWER : Kind.SERVER_OLDER);
        return new Plan(kind, localVersion, server);
    }

    /**
     * 版本号比较：按 {@code .} / {@code -} / {@code +} 切段，两边都是数字就按数值比，
     * 否则按字典序比；段数不同则短的那个补 0。
     *
     * <p>只做「够用」的比较：{@code 2.0.0 < 2.0.1}、{@code 2.0.0 < 2.1}、
     * {@code 2.0.0-beta < 2.0.0}（预发布排在正式版之前）。</p>
     *
     * @return 负数表示 a 比 b 旧，0 表示相同，正数表示 a 比 b 新
     */
    public static int compareVersions(String a, String b) {
        String left = a == null ? "" : a.trim();
        String right = b == null ? "" : b.trim();
        if (left.equals(right)) {
            return 0;
        }
        String[] as = left.split("[.\\-+]");
        String[] bs = right.split("[.\\-+]");
        int n = Math.max(as.length, bs.length);
        for (int i = 0; i < n; i++) {
            String x = i < as.length ? as[i] : "";
            String y = i < bs.length ? bs[i] : "";
            if (x.equals(y)) {
                continue;
            }
            boolean xNum = isNumber(x);
            boolean yNum = isNumber(y);
            // 缺段：对方是数字就当 0（2.0 与 2.0.0 相同）；
            // 对方是预发布标识时，缺段这一侧就是正式版，反而更新。
            if (x.isEmpty()) {
                if (!yNum) {
                    return 1;
                }
                x = "0";
                xNum = true;
            } else if (y.isEmpty()) {
                if (!xNum) {
                    return -1;
                }
                y = "0";
                yNum = true;
            }
            if (xNum && yNum) {
                int cmp = Long.compare(parseLong(x), parseLong(y));
                if (cmp != 0) {
                    return cmp < 0 ? -1 : 1;
                }
                continue;
            }
            // 预发布标识（非数字段）排在纯数字之后：2.0.0-beta < 2.0.0
            if (xNum != yNum) {
                return xNum ? 1 : -1;
            }
            int cmp = x.toLowerCase(Locale.ROOT).compareTo(y.toLowerCase(Locale.ROOT));
            if (cmp != 0) {
                return cmp < 0 ? -1 : 1;
            }
        }
        return 0;
    }

    private static boolean isNumber(String segment) {
        if (segment.isEmpty()) {
            return false;
        }
        for (int i = 0; i < segment.length(); i++) {
            if (!Character.isDigit(segment.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static long parseLong(String digits) {
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException e) {
            // 超长数字串：退化成按长度比，长度相同再按字典序
            return digits.length() > 18 ? Long.MAX_VALUE : 0L;
        }
    }

    /**
     * 拉取服务器登记的模组信息（{@code GET /api/v1/mod}）。
     *
     * @return 网络失败或响应不可解析时为空
     */
    public static Optional<ServerMod> fetch(String baseUrl) {
        String root = normalize(baseUrl);
        if (root == null) {
            return Optional.empty();
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(root + "/api/v1/mod"))
                    .timeout(REQUEST_TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<String> response = CLIENT.send(request,
                    HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                return Optional.empty();
            }
            return Optional.of(ServerMod.parse(response.body()));
        } catch (Exception e) {
            // 老服务器根本没有这条路由（404）——那就当拿不到，不要打断玩家
            return Optional.empty();
        }
    }

    /** 下载结果。 */
    public record Outcome(boolean queued, String message, Path downloaded) {

        public Outcome {
            message = message == null ? "" : message;
        }
    }

    /**
     * 下载服务器上的模组，并排进 pending 队列，等游戏退出后由 ApplyHelper 换上去。
     *
     * <p>为什么不当场替换：正在运行的 jar 在 Windows 上是被锁住的，改不了。
     * 所以走和普通文件同步一样的路子——先下到 staging，登记成「需重启的替换」，
     * 退出后 helper 应用，下次启动就是新版。</p>
     *
     * @param baseUrl            同步源根地址
     * @param gameDir            游戏目录
     * @param server             服务器模组信息（必须 {@link ServerMod#downloadable()}）
     * @param targetRelativePath 要替换的相对路径，如 {@code mods/FTYUpater-2.0.1.jar}
     */
    public static Outcome downloadAndQueue(String baseUrl, Path gameDir, ServerMod server,
                                           String targetRelativePath) {
        if (server == null || !server.downloadable()) {
            return new Outcome(false, "服务器没有提供可下载的模组", null);
        }
        if (targetRelativePath == null || targetRelativePath.isBlank()) {
            return new Outcome(false, "不知道该把模组放到哪里", null);
        }
        String root = normalize(baseUrl);
        if (root == null) {
            return new Outcome(false, "同步源地址为空", null);
        }

        SyncPaths paths = new SyncPaths(gameDir);
        Path staging = paths.root().resolve("staging").resolve("bootstrap");
        Path part = staging.resolve(server.sha256() + ".part");
        Path staged = staging.resolve(server.sha256());
        try {
            Files.createDirectories(staging);
            HttpRequest request = HttpRequest.newBuilder(URI.create(root + server.downloadPath()))
                    .timeout(Duration.ofSeconds(60))
                    .GET()
                    .build();
            HttpResponse<Path> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofFile(part));
            if (response.statusCode() != 200) {
                Files.deleteIfExists(part);
                return new Outcome(false, "下载模组失败：HTTP " + response.statusCode(), null);
            }
            String actual = Hash.sha256(part);
            if (!actual.equals(server.sha256())) {
                Files.deleteIfExists(part);
                return new Outcome(false,
                        "下载的模组校验不符：期望 " + server.sha256() + "，实际 " + actual, null);
            }
            Files.move(part, staged, StandardCopyOption.REPLACE_EXISTING);

            PendingOp op = new PendingOp(PendingOp.Operation.REPLACE, targetRelativePath,
                    server.sha256(), Instant.now().toString());
            new PendingQueue(paths.pendingFile()).append(List.of(op));

            return new Outcome(true,
                    "已下载同步模组 " + server.version() + "（" + humanSize(server.size())
                            + "），退出游戏后自动换上，下次启动就是新版。", staged);
        } catch (IOException e) {
            return new Outcome(false, "下载模组失败：" + e, null);
        } catch (InterruptedException e) {
            // 被中断就恢复中断标记，别把「取消」当成「失败」悄悄吞掉
            Thread.currentThread().interrupt();
            return new Outcome(false, "下载模组被中断", null);
        } catch (RuntimeException e) {
            return new Outcome(false, "登记模组替换失败：" + e, null);
        }
    }

    /** 从代码源位置推断「自己的 jar 在 mods/ 下叫什么」。开发环境（classes 目录）返回空。 */
    public static Optional<String> ownJarName() {
        try {
            var source = ModBootstrap.class.getProtectionDomain().getCodeSource();
            if (source == null) {
                return Optional.empty();
            }
            Path location = Path.of(source.getLocation().toURI());
            if (!Files.isRegularFile(location)) {
                return Optional.empty();
            }
            Path name = location.getFileName();
            return name == null ? Optional.empty() : Optional.of(name.toString());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static String humanSize(long bytes) {
        if (bytes < 0) {
            return "未知大小";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.ROOT, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.ROOT, "%.1f MB", mb);
        }
        return String.format(Locale.ROOT, "%.1f GB", mb / 1024.0);
    }

    private static String normalize(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return null;
        }
        String normalized = baseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isEmpty() ? null : normalized;
    }
}

package com.ftysync.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 哈希缓存：文件 mtime + size 没变就复用上次算出的 SHA256。
 *
 * <p>为什么需要它：整合包动辄上万个文件，全量重算一遍要几十秒。服务端每个
 * {@code rescanIntervalSeconds} 都会重扫，客户端每次进服检查也会重扫——不缓存的话
 * 磁盘会被反复读穿，而且大整合包永远追不上扫描间隔。</p>
 *
 * <p>正确性依据：同一路径下 mtime 与 size 都没变，就认为内容没变。这不能防住
 * 「改了内容又刻意还原 mtime」这种刻意构造，但对整合包同步来说足够了；真出错时
 * 下载后的哈希校验会兜住（{@code SyncEngine} 校验不符即判失败重试）。</p>
 *
 * <p>缓存文件是普通 JSON，损坏就当作空缓存重建，绝不让它挡住同步。</p>
 */
public final class HashCache {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Type MAP_TYPE = new TypeToken<Map<String, Entry>>() { }.getType();

    /** 一条缓存记录：文件元信息 + 当时算出的哈希。 */
    public record Entry(long mtime, long size, String sha256) {
        public Entry {
            if (sha256 == null || !Hash.isSha256(sha256)) {
                throw new IllegalArgumentException("缓存的哈希必须是 64 位十六进制");
            }
            // 统一小写：哈希在比较时不能因为大小写不同而误判成两个值
            sha256 = Hash.normalize(sha256);
        }
    }

    private final Path file;
    private final Map<String, Entry> entries;

    /**
     * @param file 缓存文件路径；父目录不存在会自动创建
     */
    public HashCache(Path file) {
        this.file = Objects.requireNonNull(file, "file");
        this.entries = load(file);
    }

    /** 缓存文件路径。 */
    public Path file() {
        return file;
    }

    /** 当前缓存条数（诊断用）。 */
    public int size() {
        return entries.size();
    }

    /**
     * 取文件的 SHA256，命中缓存则跳过读取。
     *
     * @param target 实际文件
     * @param key    缓存键（通常是对外公布的相对路径；必须稳定，不要传绝对路径）
     * @return 64 位十六进制哈希
     * @throws IOException 读文件失败
     */
    public String sha256Of(Path target, String key) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(key, "key");
        long mtime = Files.getLastModifiedTime(target).toMillis();
        long size = Files.size(target);

        Entry cached = entries.get(key);
        if (cached != null && cached.mtime() == mtime && cached.size() == size) {
            return cached.sha256();
        }
        String sha = Hash.sha256(target);
        entries.put(key, new Entry(mtime, size, sha));
        return sha;
    }

    /**
     * 顺手把缓存里已经不存在的键丢掉，避免缓存文件无限增长。
     *
     * @param liveKeys 本次扫描实际见到的全部键
     * @return 被丢掉的条数
     */
    public int retainOnly(Iterable<String> liveKeys) {
        Map<String, Entry> kept = new LinkedHashMap<>();
        for (String key : liveKeys) {
            Entry entry = entries.get(key);
            if (entry != null) {
                kept.put(key, entry);
            }
        }
        int dropped = entries.size() - kept.size();
        entries.clear();
        entries.putAll(kept);
        return dropped;
    }

    /** 原子写入磁盘；父目录不存在会创建。失败抛 {@link java.io.UncheckedIOException}。 */
    public void save() {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            byte[] bytes = GSON.toJson(entries, MAP_TYPE).getBytes(StandardCharsets.UTF_8);
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(temp, bytes);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("保存哈希缓存失败: " + file, e);
        }
    }

    private static Map<String, Entry> load(Path file) {
        Map<String, Entry> result = new LinkedHashMap<>();
        if (!Files.isRegularFile(file)) {
            return result;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            com.google.gson.JsonElement root = com.google.gson.JsonParser.parseString(json);
            if (!root.isJsonObject()) {
                return result;
            }
            // 兼容两种形状：扁平 map（本类 save 写的）与 {version, entries:{...}} 包装。
            // 认包装是为了以后能加版本号而不破坏旧文件。
            com.google.gson.JsonObject map = root.getAsJsonObject();
            com.google.gson.JsonElement wrapped = map.get("entries");
            if (wrapped != null && wrapped.isJsonObject()) {
                map = wrapped.getAsJsonObject();
            }
            // 逐条解析：一条脏数据只丢那一条，不让整个缓存作废。
            // （直接用 GSON.fromJson 一次性反序列化的话，单条非法就会让整体抛异常。）
            for (Map.Entry<String, com.google.gson.JsonElement> e : map.entrySet()) {
                if (e.getKey() == null || !e.getValue().isJsonObject()) {
                    continue;
                }
                try {
                    com.google.gson.JsonObject item = e.getValue().getAsJsonObject();
                    result.put(e.getKey(), new Entry(
                            item.get("mtime").getAsLong(),
                            item.get("size").getAsLong(),
                            item.get("sha256").getAsString()));
                } catch (RuntimeException skip) {
                    // 这一条坏了，跳过它
                }
            }
        } catch (IOException | RuntimeException e) {
            // 缓存整个坏了不是错误，重建即可
            return new LinkedHashMap<>();
        }
        return result;
    }
}

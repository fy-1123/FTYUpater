package com.ftysync.server;

import com.ftysync.core.Hash;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 服务端「同步模组自身」的产物信息，供 {@code GET /api/v1/mod} 使用。
 *
 * <p>为什么需要它：客户端模组和服务器模组必须版本一致才能谈同步协议。如果服务器换了
 * 新版本、协议也变了，旧客户端可能连清单都读不懂——它没法用「未来的协议」去下载
 * 「未来的自己」。所以要先有一条**固定不变**的最小接口，让旧客户端能把新模组取回去，
 * 下次启动换成新模组，再用新协议做真正的同步。这就是自举（bootstrap）。</p>
 *
 * <p>这条接口的返回格式一旦发布就不能再改字段含义，只能加字段——它得对
 * 「所有历史版本的客户端」都保持可读。</p>
 */
public record ModArtifact(String version, String sha256, long size) {

    public ModArtifact {
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("模组版本不能为空");
        }
        sha256 = Hash.normalize(sha256);
        if (size < 0) {
            throw new IllegalArgumentException("模组大小不能为负");
        }
    }

    /**
     * 从磁盘上的自身 jar 构造。
     *
     * @param jar 服务端正在运行的模组 jar
     * @return 开发环境（classes 目录、没有 jar）返回 empty
     */
    public static Optional<ModArtifact> fromJar(Path jar, String version) throws IOException {
        if (jar == null || !Files.isRegularFile(jar)) {
            return Optional.empty();
        }
        return Optional.of(new ModArtifact(version, Hash.sha256(jar), Files.size(jar)));
    }

    /** 下载地址（相对站点根，客户端自己拼 baseUrl）。 */
    public String downloadPath() {
        return "/api/v1/files/" + sha256;
    }
}

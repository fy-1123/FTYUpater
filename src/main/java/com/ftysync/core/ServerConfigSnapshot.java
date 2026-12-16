package com.ftysync.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 一次运行时启动时「实际生效」的服务端配置快照。
 *
 * <p>热重载的关键不是「重新读文件」——Forge 自己就盯着配置文件，值随时是最新的。
 * 关键是判断「这些新值会不会让已经跑起来的运行时失效」：端口变了要换监听，
 * 监听地址变了要换网卡，clientpack 目录变了扫描器整个要重建……而
 * {@code blacklist} 改了一个通配符，其实只影响下一次发布，不需要重启服务。</p>
 *
 * <p>所以这里只收「重建运行时才有意义」的键。{@code blacklist}、{@code packId}、
 * {@code retainGenerations} 虽然也进 {@link com.ftysync.server.PackPublisher}，
 * 但它们在下一次 {@code /ftyupater publish} 时自然被读到，不值得为它们断一次服务。</p>
 */
public record ServerConfigSnapshot(boolean enabled,
                                   int httpPort,
                                   String bindAddress,
                                   String clientpackFolder,
                                   boolean advertiseSyncSource,
                                   String publicSyncUrl) {

    public ServerConfigSnapshot {
        bindAddress = bindAddress == null ? "" : bindAddress.trim();
        clientpackFolder = clientpackFolder == null ? "" : clientpackFolder.trim();
        publicSyncUrl = publicSyncUrl == null ? "" : publicSyncUrl.trim();
    }

    /** 从当前配置读一份快照。 */
    public static ServerConfigSnapshot capture() {
        var server = com.ftysync.ModConfig.SERVER;
        return new ServerConfigSnapshot(
                server.enabled.get(),
                server.httpPort.get(),
                server.bindAddress.get(),
                server.clientpackFolder.get(),
                server.advertiseSyncSource.get(),
                server.publicSyncUrl.get());
    }

    /**
     * 与另一份快照比，列出「会要求重建运行时」的差异。
     *
     * <p>返回的每条都是给人看的中文，形如 {@code httpPort：8081 → 8082}。</p>
     */
    public List<String> differences(ServerConfigSnapshot other) {
        List<String> changes = new ArrayList<>();
        if (other == null) {
            changes.add("没有记录到上一次生效的配置");
            return changes;
        }
        if (enabled != other.enabled) {
            changes.add("enabled：" + enabled + " → " + other.enabled);
        }
        if (httpPort != other.httpPort) {
            changes.add("httpPort：" + httpPort + " → " + other.httpPort);
        }
        if (!bindAddress.equals(other.bindAddress)) {
            changes.add("bindAddress：" + describeBlank(bindAddress) + " → " + describeBlank(other.bindAddress));
        }
        if (!clientpackFolder.equals(other.clientpackFolder)) {
            changes.add("clientpackFolder：" + describeBlank(clientpackFolder)
                    + " → " + describeBlank(other.clientpackFolder));
        }
        if (advertiseSyncSource != other.advertiseSyncSource) {
            changes.add("advertiseSyncSource：" + advertiseSyncSource + " → " + other.advertiseSyncSource);
        }
        if (!publicSyncUrl.equals(other.publicSyncUrl)) {
            changes.add("publicSyncUrl：" + describeBlank(publicSyncUrl) + " → " + describeBlank(other.publicSyncUrl));
        }
        return changes;
    }

    /** 配置里留空是有意义的（= 自动探测），文案上要说清，别只显示一对引号。 */
    private static String describeBlank(String value) {
        return value == null || value.isEmpty() ? "(空)" : value;
    }

    /** 快照相等即「不需要重建」。record 的 equals 已经够用，这里只是让调用点读起来更清楚。 */
    public boolean sameAs(ServerConfigSnapshot other) {
        return Objects.equals(this, other);
    }
}

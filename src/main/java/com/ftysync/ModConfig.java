package com.ftysync;

import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

/**
 * 服务端与客户端的 Forge 配置定义。
 *
 * <p>服务端写入 {@code ftyupater-server.toml}，客户端写入 {@code ftyupater-client.toml}。
 * 键说明见 docs/protocol.md 与 README.md。</p>
 */
public final class ModConfig {

    public static final ForgeConfigSpec SERVER_SPEC;
    public static final Server SERVER;
    public static final ForgeConfigSpec CLIENT_SPEC;
    public static final Client CLIENT;

    static {
        var sp = new ForgeConfigSpec.Builder().configure(Server::new);
        SERVER_SPEC = sp.getRight();
        SERVER = sp.getLeft();

        var cp = new ForgeConfigSpec.Builder().configure(Client::new);
        CLIENT_SPEC = cp.getRight();
        CLIENT = cp.getLeft();
    }

    private ModConfig() {}

    /** 服务端内置 HTTP 同步服务的设置。 */
    public static final class Server {
        public final ForgeConfigSpec.BooleanValue enabled;
        public final ForgeConfigSpec.ConfigValue<Integer> httpPort;
        public final ForgeConfigSpec.ConfigValue<String> bindAddress;
        public final ForgeConfigSpec.BooleanValue advertiseSyncSource;
        public final ForgeConfigSpec.ConfigValue<String> publicSyncUrl;
        public final ForgeConfigSpec.ConfigValue<String> clientpackFolder;
        public final ForgeConfigSpec.ConfigValue<Integer> retainGenerations;
        public final ForgeConfigSpec.BooleanValue publishOnStartup;
        public final ForgeConfigSpec.ConfigValue<List<? extends String>> blacklist;
        public final ForgeConfigSpec.ConfigValue<String> packId;

        Server(ForgeConfigSpec.Builder b) {
            b.push("server");
            enabled = b.comment("是否启动内置的 HTTP 同步服务。")
                    .define("enabled", true);
            httpPort = b.comment("同步服务的 TCP 端口。改了之后用 /ftyupater reload 生效，不必重启服务器。")
                    .defineInRange("httpPort", 8081, 1, 65535);
            bindAddress = b.comment(
                    "监听地址。填 0.0.0.0 表示所有网卡（局域网可访问）。\n"
                            + "只能填本机的 IP 或主机名——填域名、别的机器的 IP 都会启动失败。\n"
                            + "  · 所有网卡（IPv4）：0.0.0.0     · 仅本机：127.0.0.1\n"
                            + "  · 所有网卡（IPv6）：::          · 仅本机（IPv6）：::1\n"
                            + "不要在这里写方括号——[::1] 是 URL 里的写法，这里填 ::1。\n"
                            + "改了之后用 /ftyupater reload 生效。")
                    .define("bindAddress", "0.0.0.0");
            advertiseSyncSource = b.comment(
                    "进服时是否告诉客户端本服的同步源地址（用于自动检查、以及填写客户端空着的 syncUrl）。\n"
                            + "关掉就保持沉默。")
                    .define("advertiseSyncSource", true);
            publicSyncUrl = b.comment(
                    "下发给客户端的公网基地址，例如 'http://mc.example.com:8081'。\n"
                            + "留空则按 httpPort 与客户端连进来的地址自动推导。\n"
                            + "IPv6 地址必须带方括号：http://[2001:db8::1]:8081 ——\n"
                            + "写成 http://2001:db8::1:8081 会被拒绝，因为那种串既可能是\n"
                            + "「地址 2001:db8::1 的 8081 端口」，也可能是「地址 2001:db8::1:8081」，\n"
                            + "猜错会让玩家连到完全不相干的地方。")
                    .define("publicSyncUrl", "");
            clientpackFolder = b.comment(
                    "存放「仅客户端文件」的目录。**这个目录本身不出现在客户端路径里**——\n"
                            + "它的内容直接映射到游戏根目录。例如默认值 clientpack 时：\n"
                            + "  clientpack/mods/x.jar      → 客户端 mods/x.jar\n"
                            + "  clientpack/config/a.toml   → 客户端 config/a.toml\n"
                            + "所以不要在目录名里写 mods/config——写 clientpackFolder = \"ftyupater/mods\"\n"
                            + "会让里面的文件全部落到客户端游戏根目录，而不是 mods/。\n"
                            + "这里找到的文件一律按「可选」发布，玩家可以逐个不要；\n"
                            + "与服务器 mods 目录同路径的文件，一律以服务器目录为准。\n"
                            + "改了目录位置用 /ftyupater reload 生效（只改里面的文件不用）。")
                    .define("clientpackFolder", "clientpack");
            retainGenerations = b.comment(
                    "保留多少代已发布内容用于一键回退（1-20）。")
                    .defineInRange("retainGenerations", 2, 1, 20);
            publishOnStartup = b.comment(
                    "服务器启动时是否自动扫描并发布一次。\n"
                            + "默认 false：按「包体更新只由管理员指令触发」的要求，启动时也不自动扫描。\n"
                            + "新服务器第一次部署后，手动执行一次 /ftyupater publish 即可生成首个代际。\n"
                            + "只有确实想省掉这一步时才改成 true。\n"
                            + "注意：本模组不再周期性自动扫描，放完文件必须手动执行 /ftyupater publish，\n"
                            + "否则客户端拿到的还是上一代清单。")
                    .define("publishOnStartup", false);
            blacklist = b.comment(
                    "永不发布的通配符规则。含 '/' 的规则匹配整个相对路径（如 'mods/server-only.jar'）；\n"
                            + "不含 '/' 的规则只匹配文件名（如 '*.server.jar'）。不区分大小写。")
                    .defineList("blacklist", List.<String>of(), o -> o instanceof String);
            packId = b.comment(
                    "本服清单的固定 id。改了它，客户端已有的同步状态会失效。")
                    .define("packId", "fty");
            b.pop();
        }
    }

    /** 客户端同步逻辑的设置。 */
    public static final class Client {
        public final ForgeConfigSpec.BooleanValue enabled;
        public final ForgeConfigSpec.ConfigValue<String> syncUrl;
        public final ForgeConfigSpec.BooleanValue joinCheckEnabled;
        public final ForgeConfigSpec.BooleanValue autoContinueIfInSync;

        Client(ForgeConfigSpec.Builder b) {
            b.push("client");
            enabled = b.comment("是否启用客户端模组同步。")
                    .define("enabled", true);
            syncUrl = b.comment(
                    "服务器 HTTP 同步服务的基地址，例如 'http://192.168.1.100:8081'，结尾不要斜杠。\n"
                            + "留空则由 FTYUpater 在进服时自动填写。")
                    .define("syncUrl", "");
            joinCheckEnabled = b.comment(
                    "拦截每一次多人连接并显示「进服前检查」界面（探测服务器、拉清单、显示差异）。\n"
                            + "关掉则直接连接、不做任何检查。")
                    .define("joinCheckEnabled", true);
            autoContinueIfInSync = b.comment(
                    "本地文件已经与服务器一致时，跳过检查界面直接进服。")
                    .define("autoContinueIfInSync", true);
            b.pop();
        }
    }
}

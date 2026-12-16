package com.ftysync;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

@Mod(FTYUpater.MODID)
public class FTYUpater {

    public static final String MODID = "ftyupater";
    public static final Logger LOGGER = LogManager.getLogger(MODID);

    public FTYUpater() {
        ModLoadingContext.get().registerConfig(net.minecraftforge.fml.config.ModConfig.Type.COMMON,
                ModConfig.SERVER_SPEC, "ftyupater-server.toml");
        ModLoadingContext.get().registerConfig(net.minecraftforge.fml.config.ModConfig.Type.CLIENT,
                ModConfig.CLIENT_SPEC, "ftyupater-client.toml");
        // 把同步源地址通过 Forge DisplayTest 广告给客户端（status ping 的 mods 表里会带这个字符串）。
        ModLoadingContext.get().registerDisplayTest(() -> com.ftysync.client.SyncAdvert.marker(),
                (remoteVersion, isServer) -> true);
        MinecraftForge.EVENT_BUS.register(this);
        // 配置热重载监听必须挂在 MOD 总线上：ModConfigEvent 是 IModBusEvent，
        // 挂到 MinecraftForge.EVENT_BUS 上永远收不到。
        net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get()
                .getModEventBus()
                .register(ConfigReloadListener.class);
        // 客户端侧：启动时提示 pending / helper 结果。
        // 必须用 DistExecutor 包一层：ClientStartup 引用了 Minecraft 类，
        // 专用服务端直接调会 NoClassDefFoundError。runWhenOn 在服务端根本不会执行
        // 那个 Supplier，所以 ClientStartup 不会被加载。
        net.minecraftforge.fml.DistExecutor.runWhenOn(
                net.minecraftforge.api.distmarker.Dist.CLIENT,
                () -> com.ftysync.client.ClientStartup::init);
    }

    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent event) {
        ServerSyncRuntime.start();
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        ServerSyncRuntime.stop();
    }

    /** 注册 /ftyupater 指令（2.1.1 起内容发布只能手动触发）。 */
    @SubscribeEvent
    public void onRegisterCommands(net.minecraftforge.event.RegisterCommandsEvent event) {
        FTYUpaterCommands.onRegisterCommands(event);
    }

    /**
     * 配置文件在磁盘上被改动后自动重建同步服务。
     *
     * <p>Forge 自己盯着 {@code config/ftyupater-server.toml}，文件一变就会重新读盘、
     * 修正非法项、刷新所有配置值，然后发这个事件。也就是说「值」这一半 Forge 帮我们做了，
     * 缺的是「按新值重建运行时」这一半——HTTP 监听还在老端口上、扫描器还指着老目录。
     * 在这里补上，服主存盘即生效，不必再敲 {@code /ftyupater reload}（那条指令仍然保留，
     * 用于「值没变但想把服务重起一遍」或者文件监听没生效的环境）。</p>
     */
    public static final class ConfigReloadListener {
        private ConfigReloadListener() {
        }

        @SubscribeEvent
        public static void onConfigReloading(net.minecraftforge.fml.event.config.ModConfigEvent.Reloading event) {
            // 只有服务端的那份配置才影响同步服务。客户端也有同名配置（syncUrl 等），
            // 它变了不该去动服务器的监听。
            var config = event.getConfig();
            if (config == null || config.getType() != net.minecraftforge.fml.config.ModConfig.Type.COMMON) {
                return;
            }
            if (!"ftyupater-server.toml".equals(config.getFileName())) {
                return;
            }
            ServerSyncRuntime.onServerConfigChanged();
        }
    }
}

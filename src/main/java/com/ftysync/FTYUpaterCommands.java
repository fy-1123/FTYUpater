package com.ftysync;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * {@code /ftyupater} 管理员指令。
 *
 * <p>2.1.1 起内容发布不再自动周期扫描，改由这里手动触发。指令只在服务端注册，
 * 客户端敲会提示「未知命令」——这是有意的：发布是服主的操作，不是玩家的。</p>
 */
public final class FTYUpaterCommands {

    /** 指令权限等级：2 = 管理员（与 /op 同级），普通玩家敲不动。 */
    private static final int PERMISSION_ADMIN = 2;

    private FTYUpaterCommands() {
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();

        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("ftyupater")
                .requires(source -> source.hasPermission(PERMISSION_ADMIN))
                .executes(context -> {
                    context.getSource().sendSuccess(FTYUpaterCommands::usage, false);
                    return 1;
                });

        root.then(Commands.literal("publish")
                .executes(context -> publish(context.getSource())));

        root.then(Commands.literal("status")
                .executes(context -> status(context.getSource())));

        root.then(Commands.literal("reload")
                .executes(context -> reload(context.getSource())));

        dispatcher.register(root);
    }

    private static Component usage() {
        return Component.literal(
                "FTYUpater 同步管理\n"
                        + "  /ftyupater publish —— 扫描 mods/ 与 clientpack/ 并立即发布新内容\n"
                        + "  /ftyupater status  —— 查看同步服务是否在跑\n"
                        + "  /ftyupater reload  —— 按新配置重建同步服务，不必重启服务器");
    }

    /**
     * 发布要扫磁盘、算哈希，大整合包上要几十秒。绝不能在服务器主线程上同步执行，
     * 否则整服卡住；所以丢到发布线程，完成后切回主线程回话。
     */
    private static int publish(CommandSourceStack source) {
        if (!ServerSyncRuntime.isRunning()) {
            source.sendFailure(Component.literal(
                    "同步服务没有在跑，发布不了。先看服务器日志里的启动错误，"
                            + "或检查 config/ftyupater-server.toml 的 server.enabled。"));
            return 0;
        }
        if (ServerSyncRuntime.isPublishing()) {
            source.sendFailure(Component.literal("已经有一轮发布在进行中，等它结束再试。"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("开始扫描并发布，稍等一下…"), false);
        MinecraftServer server = source.getServer();
        // 只捕获名字，不捕获 source 本身：source 绑在玩家实体上，玩家中途退出就失效了。
        String name = source.getTextName();
        ServerSyncRuntime.publishAsync(report -> server.execute(() -> {
            // 结果回给所有管理员，而不是只有敲指令的那一个——发布是全服事件，
            // 几个 op 同时在服上时都该知道这次到底发没发出去。
            Component message = Component.literal(report.describe());
            for (var player : server.getPlayerList().getPlayers()) {
                if (player.hasPermissions(PERMISSION_ADMIN)) {
                    player.sendSystemMessage(message);
                }
            }
            if (report.ok()) {
                FTYUpater.LOGGER.info("FTYUpater 手动发布完成（由 {} 触发）：{}", name, report.oneLine());
            } else {
                FTYUpater.LOGGER.warn("FTYUpater 手动发布失败（由 {} 触发）: {}", name, report.error());
            }
        }));
        return 1;
    }

    private static int status(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal(ServerSyncRuntime.statusLine()), false);
        return 1;
    }

    /**
     * 按新配置重建同步服务。
     *
     * <p>改 {@code httpPort} / {@code bindAddress} / {@code clientpackFolder} 这类键之后，
     * 光让 Forge 重新读值没有用——HTTP 监听、扫描器、发布器都是启动时按当时的配置建出来的
     * 对象，必须整段重建。以前只能重启服务器，这对一个跑着几十人的整合包服来说太重了。</p>
     *
     * <p>重建会短暂断开同步服务（客户端那一瞬间连不上，但不会掉线，同步本来也只在进服时用），
     * 所以配置没变时直接跳过，不做无意义的断连。</p>
     */
    private static int reload(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal("正在按新配置重建同步服务…"), false);
        MinecraftServer server = source.getServer();
        String name = source.getTextName();
        ServerSyncRuntime.reloadAsync(report -> server.execute(() -> {
            Component message = Component.literal(report.describe());
            for (var player : server.getPlayerList().getPlayers()) {
                if (player.hasPermissions(PERMISSION_ADMIN)) {
                    player.sendSystemMessage(message);
                }
            }
            if (report.ok()) {
                FTYUpater.LOGGER.info("FTYUpater 配置已重载（由 {} 触发）：{}", name, report.oneLine());
            } else {
                FTYUpater.LOGGER.warn("FTYUpater 配置重载失败（由 {} 触发）: {}", name, report.error());
            }
        }));
        return 1;
    }
}

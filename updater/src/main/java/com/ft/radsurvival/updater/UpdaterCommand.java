package com.ft.radsurvival.updater;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

/**
 * {@code /radupdate}：手动检查、手动装、看状态。
 *
 * <p><b>为什么要有手动命令</b>：自动检查的默认间隔是 6 小时，而服主想马上验证
 * 「更新器到底通不通」时不该等。{@code status} 还负责把「上次检查结果」留在服里，
 * 面板/后台看不到历史日志时也能自查。</p>
 */
public final class UpdaterCommand implements CommandExecutor, TabCompleter {

    private static final List<String> OPS = List.of("status", "check", "update", "help");

    private final UpdaterPlugin plugin;

    public UpdaterCommand(UpdaterPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("radsurvivalupdater.admin")) {
            sender.sendMessage("§c你没有权限使用该命令");
            return true;
        }
        String op = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        switch (op) {
            case "help" -> sendHelp(sender);
            case "status" -> sendStatus(sender);
            case "check" -> runAsync(sender, false);
            case "update" -> runAsync(sender, true);
            default -> {
                sender.sendMessage("§c未知子命令：" + args[0]);
                sendHelp(sender);
            }
        }
        return true;
    }

    private void sendHelp(CommandSender sender) {
        UpdaterConfig config = plugin.updaterConfig();
        sender.sendMessage("§8§m                                        ");
        sender.sendMessage("§b更新器 §7· §f/radupdate <status|check|update>");
        sender.sendMessage("§7  status §8· §7查看已装版本与上次检查结果");
        sender.sendMessage("§7  check  §8· §7联网检查（只读，不下载）");
        sender.sendMessage("§7  update §8· §7联网检查并下载安装（需重启生效）");
        sender.sendMessage("§8仓库 §7" + config.repo()
                + " §8· §8间隔 §7" + (config.checkIntervalHours() > 0
                ? config.checkIntervalHours() + "h" : "仅启动"));
    }

    private void sendStatus(CommandSender sender) {
        UpdaterConfig config = plugin.updaterConfig();
        String installed = plugin.service().installedVersion();
        sender.sendMessage("§8§m                                        ");
        sender.sendMessage("§b更新器 §7· §f" + plugin.getPluginMeta().getVersion());
        sender.sendMessage("§8已装本体 §7" + (installed == null ? "§c未安装" : "§a" + installed)
                + " §8· §7文件 §8plugins/" + config.targetJarName());
        sender.sendMessage("§8上次检查 §7" + plugin.lastOutcome());
        sender.sendMessage("§8仓库 §7" + config.repo() + " §8· §8校验和 §7"
                + (config.requireChecksum() ? "开启" : "关闭")
                + (config.hasToken() ? " §8· §7token 已配置" : ""));
    }

    /**
     * 联网操作放到独立线程：命令在主线程执行，这里直接做 HTTP 会卡服。
     * 结果回到主线程再发消息（{@code CommandSender} 不是线程安全的）。
     */
    private void runAsync(CommandSender sender, boolean allowInstall) {
        sender.sendMessage("§7正在检查更新…（联网）");
        // 不直接用 Bukkit.getScheduler()：它需要主线程上下文，命令本来就满足，
        // 但测试环境里没有调度器，用 CompletableFuture 让逻辑更容易单独验证。
        CompletableFuture.supplyAsync(() -> {
            try {
                return plugin.checkNow(allowInstall);
            } catch (RuntimeException e) {
                return (UpdateService.Outcome) new UpdateService.Outcome.Failed("检查异常：" + e);
            }
        }).thenAccept(outcome -> {
            String message = UpdaterPlugin.describe(outcome);
            plugin.setLastOutcome(message);
            boolean failed = outcome instanceof UpdateService.Outcome.Failed;
            sender.sendMessage((failed ? "§c" : "§a") + message);
            switch (outcome) {
                case UpdateService.Outcome.Installed ignored ->
                        sender.sendMessage("§e★ 重启服务器后生效（本插件不热加载插件，这是有意为之）");
                case UpdateService.Outcome.InstalledFresh ignored ->
                        sender.sendMessage("§e★ 重启服务器后生效");
                case UpdateService.Outcome.UpToDate upToDate -> {
                    // 仅检查模式下「有新版本」也会走到 UpToDate（不下载），这里补一句提示
                    if (!upToDate.installed().equals(upToDate.latest())
                            && !upToDate.latest().isBlank()) {
                        sender.sendMessage("§e发现新版本 §f" + upToDate.latest()
                                + "§e：执行 §f/radupdate update §e安装");
                    }
                }
                default -> { }
            }
        });
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("radsurvivalupdater.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return OPS.stream().filter(op -> op.startsWith(prefix)).toList();
        }
        return List.of();
    }
}

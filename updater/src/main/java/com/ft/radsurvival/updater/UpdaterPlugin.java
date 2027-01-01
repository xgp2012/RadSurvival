package com.ft.radsurvival.updater;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * RadSurvival 更新器。
 *
 * <p><b>它解决什么</b>：服主只需要装这一个 jar，不再手动下载/替换本体。
 * 更新器在启用时（以及每隔若干小时）查一次 GitHub 的最新发布，把本体
 * 装到 {@code plugins/RadSurvival.jar}。</p>
 *
 * <p><b>它刻意不做什么</b>：</p>
 * <ul>
 *   <li><b>不热加载/热替换已加载的插件</b>。Bukkit 官方不支持运行期加载插件，
 *       Paper 更是在 1.20.5 之后重写了插件装载管线；硬做出来的是「看起来能用、
 *       出事无法解释」的东西。所以更新器只负责把文件换对，重启由服主/面板决定。</li>
 *   <li><b>不自动重启服务器</b>。重启是服主的决定，不是插件的事——
 *       半夜自动重启会打断玩家，而且失败时没人看着。</li>
 *   <li><b>不下载非官方来源</b>。只认 config 里那一个仓库的 release 资产。</li>
 * </ul>
 *
 * <p><b>为什么所有网络操作都在自己的单线程池里</b>：Bukkit 主线程做 HTTP 会卡服。
 * 用独立线程池而不是 {@code runTaskAsynchronously}，是因为更新检查可能在禁用阶段
 * 还在跑，独立池能干净地 shutdown。</p>
 */
public final class UpdaterPlugin extends JavaPlugin {

    /** 本体所需的最低服务端版本（与服务端 api-version 口径一致）。 */
    private static final String BODY_MIN_SERVER = "1.21.11";

    private ScheduledExecutorService executor;
    private UpdaterConfig config;
    private UpdateService service;

    /** 最近一次检查结论（给 /radupdate status 用）。 */
    private volatile String lastOutcome = "尚未检查";

    @Override
    public void onEnable() {
        config = loadConfig();
        for (String warning : config.warnings()) {
            getLogger().warning(warning);
        }

        Path dataDir = getDataFolder().toPath();
        Path pluginsDir = dataDir.toAbsolutePath().getParent();
        if (pluginsDir == null) {
            getLogger().severe("无法定位 plugins/ 目录，更新器已停用");
            return;
        }

        // token 只用于 api.github.com；这里不做任何日志输出，避免泄露
        ReleaseSource source = new ReleaseSource.Github(config.repo(), config.githubToken());
        service = new UpdateService(source, config, pluginsDir, dataDir.resolve("state.properties"),
                message -> getLogger().info(message),
                message -> getLogger().warning(message));

        warnIfServerTooOld();

        var command = getCommand("radupdate");
        if (command != null) {
            UpdaterCommand executor = new UpdaterCommand(this);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        } else {
            getLogger().warning("plugin.yml 里没有 radupdate 命令，手动命令不可用（自动更新不受影响）");
        }

        if (!config.enabled()) {
            getLogger().info("更新器已在 config.yml 中关闭（enabled: false），仅保留 /radupdate 手动命令");
            return;
        }

        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "RadSurvivalUpdater");
            thread.setDaemon(true);
            return thread;
        });

        // 启动后延迟 5 秒再查：让其它插件先装完，也让日志顺序更好读
        executor.schedule(this::runCheck, 5, TimeUnit.SECONDS);
        if (config.checkIntervalHours() > 0) {
            long hours = config.checkIntervalHours();
            executor.scheduleWithFixedDelay(this::runCheck, hours, hours, TimeUnit.HOURS);
        }

        getLogger().info("更新器已启用 · 仓库 " + config.repo()
                + " · 每 " + (config.checkIntervalHours() > 0 ? config.checkIntervalHours() + " 小时" : "仅启动时") + "检查"
                + " · 校验和 " + (config.requireChecksum() ? "开启" : "关闭")
                + (config.hasToken() ? " · 已配置 token" : ""));
    }

    /**
     * 读配置；文件不存在时生成一份带注释的默认配置。
     *
     * <p>写盘失败不算致命：直接用默认值继续，只是服主改不了配置。</p>
     */
    private UpdaterConfig loadConfig() {
        Path file = getDataFolder().toPath().resolve("config.yml");
        if (!Files.exists(file)) {
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(file, UpdaterConfig.defaultFileContent(), StandardCharsets.UTF_8);
                getLogger().info("已生成默认配置：" + file);
            } catch (IOException e) {
                getLogger().warning("无法写入默认配置（将使用内置默认值）：" + e.getMessage());
            }
            return UpdaterConfig.defaults();
        }
        try (InputStream in = Files.newInputStream(file)) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return UpdaterConfig.parse(text);
        } catch (IOException e) {
            getLogger().warning("读取配置失败，使用内置默认值：" + e.getMessage());
            return UpdaterConfig.defaults();
        }
    }

    /** 服务端太老时明确说清楚，而不是让服主对着「插件没加载」猜。 */
    private void warnIfServerTooOld() {
        String server = Bukkit.getMinecraftVersion();
        Integer serverValue = numericVersion(server);
        Integer floor = numericVersion(BODY_MIN_SERVER);
        if (serverValue != null && floor != null && serverValue < floor) {
            getLogger().warning("当前服务端 " + server + " 低于本体要求的 " + BODY_MIN_SERVER
                    + "：更新器会把本体装好，但本体不会在这个服务端上加载。请先升级服务端。");
        }
    }

    /** 把 "1.21.11" 压成一个可比的整数（主*10000+次*100+补丁）。解析失败返回 null。 */
    static Integer numericVersion(String version) {
        if (version == null) {
            return null;
        }
        String[] parts = version.trim().split("\\.");
        if (parts.length < 2) {
            return null;
        }
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = Integer.parseInt(parts[1]);
            int patch = parts.length >= 3 ? Integer.parseInt(parts[2].replaceAll("\\D.*$", "")) : 0;
            return major * 10_000 + minor * 100 + patch;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 一次检查（线程池里跑；异常绝不外泄，否则周期任务会被静默取消）。 */
    private void runCheck() {
        try {
            UpdateService.Outcome outcome = service.check(true);
            lastOutcome = describe(outcome);
            switch (outcome) {
                case UpdateService.Outcome.UpToDate upToDate ->
                        getLogger().info("本体已是最新（本地 " + upToDate.installed() + "）");
                case UpdateService.Outcome.Installed installed -> {
                    getLogger().info("本体已更新：" + nullToDash(installed.from()) + " → " + installed.to());
                    getLogger().info("★ 重启服务器后生效（本插件不热加载插件，这是有意为之）");
                }
                case UpdateService.Outcome.InstalledFresh fresh -> {
                    getLogger().info("已安装本体：" + fresh.to());
                    getLogger().info("★ 重启服务器后生效");
                }
                case UpdateService.Outcome.NoAsset noAsset -> getLogger().warning("未安装：" + noAsset.reason());
                case UpdateService.Outcome.Failed failed -> getLogger().warning("检查更新失败：" + failed.reason());
            }
        } catch (Throwable t) {
            // 周期任务抛异常会被 ScheduledExecutor 永久取消——这里必须吃掉
            getLogger().log(Level.WARNING, "检查更新时出现未预期错误", t);
            lastOutcome = "检查异常：" + t;
        }
    }

    private static String nullToDash(String value) {
        return value == null ? "（无）" : value;
    }

    /** 把结论渲染成一句人能读的话。 */
    static String describe(UpdateService.Outcome outcome) {
        return switch (outcome) {
            case UpdateService.Outcome.UpToDate upToDate ->
                    "已是最新（本地 " + upToDate.installed() + "，远端 " + upToDate.latest() + "）";
            case UpdateService.Outcome.Installed installed ->
                    "已更新 " + nullToDash(installed.from()) + " → " + installed.to() + "（重启后生效）";
            case UpdateService.Outcome.InstalledFresh fresh ->
                    "已安装 " + fresh.to() + "（重启后生效）";
            case UpdateService.Outcome.NoAsset noAsset -> "未安装：" + noAsset.reason();
            case UpdateService.Outcome.Failed failed -> "失败：" + failed.reason();
        };
    }

    /**
     * 供命令层调用的同步检查（命令在主线程，但检查要走网络，所以由调用方切线程）。
     */
    UpdateService.Outcome checkNow(boolean allowInstall) {
        return service.check(allowInstall);
    }

    UpdateService service() {
        return service;
    }

    UpdaterConfig updaterConfig() {
        return config;
    }

    String lastOutcome() {
        return lastOutcome;
    }

    void setLastOutcome(String outcome) {
        this.lastOutcome = outcome;
    }

    @Override
    public void onDisable() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }
}

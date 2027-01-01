package com.ft.radsurvival.updater;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 更新判定的全部逻辑（不依赖 Bukkit，可直接单测）。
 *
 * <p><b>这个类只做三件事</b>：查发布 → 决定要不要装 → 装。它不碰 Bukkit 类型，
 * 所以「要不要装」这一最关键的分支可以用假发布穷举测试，而不是只能靠真机撞。</p>
 *
 * <p><b>失败一律不改动现场</b>：下载、校验、身份检查任何一步失败，已有 jar 保持原样。
 * 更新器把一个能跑的插件换成半截文件，是比「没更新成功」严重得多的事故。</p>
 */
public final class UpdateService {

    /** 一次检查的结论。 */
    public sealed interface Outcome {

        /** 已是最新（或本地版本无法比较但明确不旧）。 */
        record UpToDate(String installed, String latest) implements Outcome { }

        /** 有新版本，且已安装成功。 */
        record Installed(String from, String to, Path target, Path backup) implements Outcome { }

        /** 本地没有本体，已按最新发布安装。 */
        record InstalledFresh(String to, Path target) implements Outcome { }

        /** 检查成功但没有可装的资产（例如资产命名不合规）。 */
        record NoAsset(String reason) implements Outcome { }

        /** 失败原因（网络、校验、身份）。 */
        record Failed(String reason) implements Outcome { }
    }

    private final ReleaseSource source;
    private final UpdaterConfig config;
    private final Path pluginsDir;
    private final Path stateFile;
    private final Consumer<String> info;
    private final Consumer<String> warn;

    /**
     * @param pluginsDir 服务端的 {@code plugins/} 目录
     * @param stateFile  记录 ETag 与上次结果的小文件（放更新器自己的数据目录）
     * @param info       正常日志出口（可注入以便测试断言）
     * @param warn       告警日志出口
     */
    public UpdateService(ReleaseSource source, UpdaterConfig config, Path pluginsDir, Path stateFile,
                         Consumer<String> info, Consumer<String> warn) {
        this.source = source;
        this.config = config;
        this.pluginsDir = pluginsDir;
        this.stateFile = stateFile;
        this.info = info;
        this.warn = warn;
    }

    /** 目标 jar 的完整路径。 */
    public Path targetJar() {
        return pluginsDir.resolve(config.targetJarName());
    }

    /**
     * 本地已装版本：优先读 jar 内的 {@code plugin.yml}（权威），读不到再看状态文件。
     *
     * @return 无法判定时返回 {@code null}
     */
    public String installedVersion() {
        Path target = targetJar();
        if (Files.exists(target)) {
            JarVerifier.JarIdentity identity = JarVerifier.readIdentity(target);
            if (identity != null && identity.version() != null && !identity.version().isBlank()) {
                return identity.version();
            }
            return null; // 文件在但读不出身份 → 交给上层决定（会重新下载覆盖）
        }
        return null;
    }

    /**
     * 执行一次检查（可能顺带安装）。
     *
     * @param allowInstall {@code false} 时只检查不下载（{@code /radupdate check}）
     */
    public Outcome check(boolean allowInstall) {
        String etag = readState(STATE_ETAG);

        ReleaseSource.Result result;
        try {
            result = source.fetchLatest(etag);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new Outcome.Failed("查询 GitHub 失败：" + e.getMessage());
        }

        return switch (result) {
            case ReleaseSource.Result.Failed failure -> new Outcome.Failed(failure.reason());
            case ReleaseSource.Result.NotModified ignored -> {
                // 304 = 自上次以来没有新发布（省掉了整包 JSON）。
                String installed = installedVersion();
                if (installed != null) {
                    yield new Outcome.UpToDate(installed, installed);
                }
                // 本地缺 jar（首装失败了、或有人手删了文件），但 304 不带任何发布信息，
                // 光靠它没法下载任何东西。这时**丢掉 ETag 再问一次**，用完整响应来补装。
                yield reinstallAfterNotModified(allowInstall);
            }
            case ReleaseSource.Result.Found found -> {
                writeState(STATE_ETAG, found.etag());
                yield handleFound(found.release(), allowInstall);
            }
        };
    }

    /**
     * 304 但本地没有本体时的补救：丢掉 ETag 重新请求完整发布。
     *
     * <p>为什么不能直接用上次的发布：我们只缓存了 ETag 和版本号，**没有缓存资产 URL**；
     * 而 304 的响应体是空的。所以要拿到下载地址，只能无条件再问一次。</p>
     */
    private Outcome reinstallAfterNotModified(boolean allowInstall) {
        ReleaseSource.Result retry;
        try {
            retry = source.fetchLatest(null); // null = 不带 If-None-Match
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new Outcome.Failed("本地缺少 " + config.targetJarName() + "，重新查询发布失败：" + e.getMessage());
        }
        return switch (retry) {
            case ReleaseSource.Result.Failed failure -> new Outcome.Failed(
                    "本地缺少 " + config.targetJarName() + "，且发布查询失败：" + failure.reason());
            case ReleaseSource.Result.NotModified ignored -> new Outcome.Failed(
                    "本地缺少 " + config.targetJarName() + "，但服务端仍返回 304（不应发生），请稍后重试");
            case ReleaseSource.Result.Found found -> {
                writeState(STATE_ETAG, found.etag());
                yield checkFresh(allowInstall, found.release());
            }
        };
    }

    private Outcome handleFound(Release release, boolean allowInstall) {
        if (!release.installable()) {
            return new Outcome.Failed("最新发布是草稿，已跳过（" + release.tag() + "）");
        }
        Optional<Release.Asset> jarAsset = release.mainJar();
        if (jarAsset.isEmpty()) {
            return new Outcome.NoAsset("发布 " + release.tag() + " 里没有形如 RadSurvival-<版本>.jar 的资产");
        }
        ReleaseVersion remote = release.version();
        if (remote == null) {
            return new Outcome.NoAsset("无法从发布名解析版本号：" + release.tag());
        }

        String installed = installedVersion();
        if (installed == null) {
            return checkFresh(allowInstall, release);
        }

        ReleaseVersion local = ReleaseVersion.parse(installed);
        if (local == null) {
            // 本地版本号不认识（例如别人 fork 后改了版本格式）：不自动覆盖，避免降级循环
            return new Outcome.Failed("本地已装版本无法解析（" + installed + "），为避免误覆盖已跳过；"
                    + "如需强制更新，删掉 plugins/" + config.targetJarName() + " 后重试");
        }
        if (!local.sameScheme(remote)) {
            return new Outcome.Failed("本地版本（" + installed + "）与发布版本（" + remote + "）编号规则不同，"
                    + "已跳过自动安装；如需更新请手动处理");
        }
        if (local.compareTo(remote) >= 0) {
            return new Outcome.UpToDate(installed, release.tag());
        }
        if (!allowInstall) {
            return new Outcome.UpToDate(installed, release.tag()); // 仅检查模式：不下载，交由调用方提示
        }
        return install(release, jarAsset.get(), installed, remote);
    }

    /** 本地没有本体（首装，或读不出身份）：按最新发布装一份。 */
    private Outcome checkFresh(boolean allowInstall, Release release) {
        if (release == null) {
            return new Outcome.Failed("本地缺少 " + config.targetJarName() + "，且本次没有拿到发布信息");
        }
        Optional<Release.Asset> jarAsset = release.mainJar();
        if (jarAsset.isEmpty()) {
            return new Outcome.NoAsset("发布 " + release.tag() + " 里没有可用的本体 jar");
        }
        if (!allowInstall) {
            return new Outcome.NoAsset("本地缺少本体，最新发布为 " + release.tag() + "（仅检查模式，未下载）");
        }
        Outcome outcome = install(release, jarAsset.get(), null, release.version());
        if (outcome instanceof Outcome.Installed installed) {
            return new Outcome.InstalledFresh(installed.to(), installed.target());
        }
        return outcome;
    }

    /** 下载 → 校验和 → 身份 → 原子替换。任何一步失败都不动现有文件。 */
    private Outcome install(Release release, Release.Asset asset, String from, ReleaseVersion version) {
        Path tempDir;
        try {
            tempDir = Files.createDirectories(pluginsDir.resolve(".updater-tmp"));
        } catch (IOException e) {
            return new Outcome.Failed("无法创建临时目录：" + e.getMessage());
        }

        Path tempJar = tempDir.resolve(config.targetJarName() + ".part");
        try {
            info.accept("开始下载 " + asset.name() + "（" + humanSize(asset.size()) + "）");
            source.downloadTo(asset.downloadUrl(), tempJar);

            Outcome checksumFailure = verifyChecksum(release, asset, tempJar);
            if (checksumFailure != null) {
                return checksumFailure;
            }

            JarVerifier.JarIdentity identity = JarVerifier.readIdentity(tempJar);
            if (identity == null) {
                return new Outcome.Failed("下载到的文件不是有效的插件 jar（读不到 plugin.yml），已放弃安装");
            }
            if (!config.expectedPluginName().equals(identity.name())) {
                return new Outcome.Failed("下载到的插件名是 " + identity.name()
                        + "，与期望的 " + config.expectedPluginName() + " 不一致，已放弃安装");
            }
            // 版本也要对得上：防止「资产名说是新版、内容其实是旧版」这种缓存/镜像错位
            ReleaseVersion contentVersion = ReleaseVersion.parse(identity.version());
            if (contentVersion != null && contentVersion.compareTo(version) != 0) {
                return new Outcome.Failed("下载到的 jar 内部版本（" + identity.version()
                        + "）与发布版本（" + version + "）不一致，已放弃安装（可能是镜像缓存错位）");
            }

            Path target = targetJar();
            Path backup = JarVerifier.install(tempJar, target);
            deleteQuietly(tempJar);
            writeState(STATE_INSTALLED, version.raw());
            info.accept("已安装 " + config.targetJarName() + " → " + version.raw()
                    + (backup == null ? "" : "（旧文件备份为 " + backup.getFileName() + "）"));
            return new Outcome.Installed(from, version.raw(), target, backup);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            deleteQuietly(tempJar);
            return new Outcome.Failed("下载或安装失败：" + e.getMessage());
        } catch (RuntimeException e) {
            deleteQuietly(tempJar);
            return new Outcome.Failed("安装时出现意外错误：" + e);
        }
    }

    /**
     * 校验和验证。
     *
     * @return 失败时返回对应的 {@link Outcome}；通过或不需要校验返回 {@code null}
     */
    private Outcome verifyChecksum(Release release, Release.Asset asset, Path downloaded) throws IOException {
        Optional<Release.Asset> checksumAsset = release.checksumFor(asset);
        if (checksumAsset.isEmpty()) {
            if (config.requireChecksum()) {
                return new Outcome.Failed("发布里没有 " + asset.name() + ".sha256，"
                        + "而配置要求必须校验（require-checksum: true），已放弃安装");
            }
            warn.accept("发布里没有校验和资产，按配置跳过校验（require-checksum: false）");
            return null;
        }

        String body;
        try {
            body = source.downloadText(checksumAsset.get().downloadUrl());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome.Failed("下载校验和时被中断");
        }
        String expected = JarVerifier.parseChecksumFile(body);
        if (expected == null) {
            return new Outcome.Failed("校验和文件内容无法解析：" + checksumAsset.get().name());
        }
        String actual = JarVerifier.sha256(downloaded);
        if (!JarVerifier.checksumMatches(expected, actual)) {
            return new Outcome.Failed("校验和不匹配（期望 " + expected.substring(0, 12)
                    + "…，实际 " + actual.substring(0, 12) + "…），文件可能在传输中损坏，已放弃安装");
        }
        return null;
    }

    // ---------------------------------------------------------------- 状态文件

    private static final String STATE_ETAG = "etag";
    private static final String STATE_INSTALLED = "installed";

    private String readState(String key) {
        if (!Files.exists(stateFile)) {
            return null;
        }
        try {
            for (String line : Files.readAllLines(stateFile, StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq > 0 && line.substring(0, eq).trim().equals(key)) {
                    return line.substring(eq + 1).trim();
                }
            }
        } catch (IOException e) {
            warn.accept("读取更新器状态失败（不影响更新）：" + e.getMessage());
        }
        return null;
    }

    private void writeState(String key, String value) {
        if (value == null) {
            return;
        }
        try {
            Files.createDirectories(stateFile.getParent());
            java.util.Properties properties = new java.util.Properties();
            if (Files.exists(stateFile)) {
                try (var in = Files.newInputStream(stateFile)) {
                    properties.load(in);
                }
            }
            properties.setProperty(key, value);
            try (var out = Files.newOutputStream(stateFile)) {
                properties.store(out, "RadSurvivalUpdater state");
            }
        } catch (IOException e) {
            warn.accept("写入更新器状态失败（不影响更新）：" + e.getMessage());
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时文件删不掉不影响结果；下次会被覆盖
        }
    }

    private static String humanSize(long bytes) {
        if (bytes < 0) {
            return "大小未知";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}

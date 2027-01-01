package com.ft.radsurvival.updater;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 更新决策逻辑：用「假发布 + 假来源」穷举分支，不联网。
 *
 * <p>重点覆盖三个**会造成真实事故**的分支：</p>
 * <ol>
 *   <li>校验和不匹配时，已有 jar 必须原样保留（不能被半截文件换掉）；</li>
 *   <li>下载到的 jar 名字/版本对不上时，同样不安装；</li>
 *   <li>本地版本比远端新时，不做「降级安装」。</li>
 * </ol>
 */
class UpdateServiceTest {

    @TempDir
    Path tempDir;

    private Path pluginsDir;
    private FakeSource source;
    private List<String> logs;

    @BeforeEach
    void setUp() throws IOException {
        pluginsDir = Files.createDirectories(tempDir.resolve("plugins"));
        source = new FakeSource();
        logs = new ArrayList<>();
    }

    private UpdateService service(UpdaterConfig config) {
        return new UpdateService(source, config, pluginsDir, tempDir.resolve("state.properties"),
                logs::add, logs::add);
    }

    // ------------------------------------------------------------------ 夹具

    /** 造一个最小可用插件 jar（plugin.yml + 一个空类名占位）。 */
    private static byte[] jarWith(String pluginName, String version) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (JarOutputStream out = new JarOutputStream(bytes)) {
            out.putNextEntry(new JarEntry("plugin.yml"));
            String yaml = "name: " + pluginName + "\nversion: '" + version + "'\nmain: x.Y\n";
            out.write(yaml.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return bytes.toByteArray();
    }

    /** 可编程的假来源：按 test 需要返回发布/失败，并记录下载与查询次数。 */
    private static final class FakeSource implements ReleaseSource {
        ReleaseSource.Result nextResult = new ReleaseSource.Result.Failed("未设置");
        /** 第二次查询的结果（用于验证「304 → 丢 ETag 重问」这条补救路径）。 */
        ReleaseSource.Result secondResult;
        byte[] jarBytes;
        String checksumText;
        String downloadError;
        int downloadCount;
        int fetchCount;

        @Override
        public Result fetchLatest(String etag) {
            fetchCount++;
            if (fetchCount >= 2 && secondResult != null) {
                return secondResult;
            }
            return nextResult;
        }

        @Override
        public String downloadText(String url) throws IOException {
            if (checksumText == null) {
                throw new IOException("没有校验和");
            }
            return checksumText;
        }

        @Override
        public void downloadTo(String url, Path target) throws IOException {
            downloadCount++;
            if (downloadError != null) {
                throw new IOException(downloadError);
            }
            try (OutputStream out = Files.newOutputStream(target)) {
                out.write(jarBytes == null ? new byte[0] : jarBytes);
            }
        }
    }

    private void publish(String tag, byte[] jar) {
        String assetName = "RadSurvival-" + tag + ".jar";
        Release.Asset jarAsset = new Release.Asset(assetName, "https://example.invalid/" + assetName, jar.length);
        Release.Asset shaAsset = new Release.Asset(assetName + ".sha256", "https://example.invalid/sha", 64);
        source.jarBytes = jar;
        source.nextResult = new ReleaseSource.Result.Found(
                new Release("RadSurvival-" + tag, List.of(jarAsset, shaAsset), false, false), "etag-1");
    }

    private void writeInstalled(String version) throws IOException {
        Files.write(pluginsDir.resolve("RadSurvival.jar"), jarWith("RadSurvival", version));
    }

    // ------------------------------------------------------------------ 用例

    @Test
    @DisplayName("本地无本体 → 首装（InstalledFresh），并把文件放到 plugins/")
    void freshInstall() throws Exception {
        byte[] jar = jarWith("RadSurvival", "2026-12-31-1");
        publish("2026-12-31-1", jar);
        source.checksumText = JarVerifier.sha256(writeTemp(jar)) + "  RadSurvival-2026-12-31-1.jar\n";

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.InstalledFresh.class);
        assertThat(pluginsDir.resolve("RadSurvival.jar")).exists();
        assertThat(logs).anyMatch(line -> line.contains("已安装"));
    }

    @Test
    @DisplayName("本地版本更新 → UpToDate，不下载（防降级）")
    void noDowngrade() throws Exception {
        writeInstalled("2026-12-31-9");
        publish("2026-12-31-2", jarWith("RadSurvival", "2026-12-31-2"));

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.UpToDate.class);
        assertThat(source.downloadCount).isZero();
        assertThat(((UpdateService.Outcome.UpToDate) outcome).installed()).isEqualTo("2026-12-31-9");
    }

    @Test
    @DisplayName("远端更新 → 安装，旧文件保留为 .bak")
    void upgradeKeepsBackup() throws Exception {
        writeInstalled("2026-12-31-2");
        byte[] jar = jarWith("RadSurvival", "2026-12-31-3");
        publish("2026-12-31-3", jar);
        source.checksumText = JarVerifier.sha256(writeTemp(jar)) + "  x.jar\n";

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.Installed.class);
        UpdateService.Outcome.Installed installed = (UpdateService.Outcome.Installed) outcome;
        assertThat(installed.from()).isEqualTo("2026-12-31-2");
        assertThat(installed.to()).isEqualTo("2026-12-31-3");
        assertThat(installed.backup()).isNotNull();
        // 备份必须仍是**旧的、可用的**插件 jar（回滚靠它），所以断言身份而不是字节长度
        JarVerifier.JarIdentity backupIdentity = JarVerifier.readIdentity(installed.backup());
        assertThat(backupIdentity).isNotNull();
        assertThat(backupIdentity.version()).isEqualTo("2026-12-31-2");
        assertThat(JarVerifier.readIdentity(installed.target()).version()).isEqualTo("2026-12-31-3");
    }

    @Test
    @DisplayName("校验和不匹配 → 拒绝安装，原 jar 一字节不动")
    void checksumMismatchLeavesOldJar() throws Exception {
        writeInstalled("2026-12-31-2");
        byte[] original = Files.readAllBytes(pluginsDir.resolve("RadSurvival.jar"));

        byte[] jar = jarWith("RadSurvival", "2026-12-31-3");
        publish("2026-12-31-3", jar);
        source.checksumText = "0".repeat(64) + "  x.jar\n"; // 故意错

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.Failed.class);
        assertThat(((UpdateService.Outcome.Failed) outcome).reason()).contains("校验和不匹配");
        assertThat(Files.readAllBytes(pluginsDir.resolve("RadSurvival.jar"))).isEqualTo(original);
        assertThat(pluginsDir.resolve("RadSurvival.jar.bak")).doesNotExist();
    }

    @Test
    @DisplayName("发布里没有校验和资产 + require-checksum: true → 拒绝安装")
    void missingChecksumRejectedWhenRequired() throws Exception {
        writeInstalled("2026-12-31-2");
        String assetName = "RadSurvival-2026-12-31-3.jar";
        source.jarBytes = jarWith("RadSurvival", "2026-12-31-3");
        source.nextResult = new ReleaseSource.Result.Found(new Release("RadSurvival-2026-12-31-3",
                List.of(new Release.Asset(assetName, "https://example.invalid/x", 1)), false, false), null);

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.Failed.class);
        assertThat(((UpdateService.Outcome.Failed) outcome).reason()).contains("没有");
    }

    @Test
    @DisplayName("require-checksum: false 时允许无校验和安装（但会记 warning）")
    void missingChecksumAllowedWhenDisabled() throws Exception {
        writeInstalled("2026-12-31-2");
        String assetName = "RadSurvival-2026-12-31-3.jar";
        source.jarBytes = jarWith("RadSurvival", "2026-12-31-3");
        source.nextResult = new ReleaseSource.Result.Found(new Release("RadSurvival-2026-12-31-3",
                List.of(new Release.Asset(assetName, "https://example.invalid/x", 1)), false, false), null);

        UpdaterConfig config = UpdaterConfig.parse("require-checksum: false");
        UpdateService.Outcome outcome = service(config).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.Installed.class);
        assertThat(logs).anyMatch(line -> line.contains("跳过校验"));
    }

    @Test
    @DisplayName("下载到的 jar 插件名不对 → 拒绝安装（防止装进不相干的东西）")
    void wrongPluginNameRejected() throws Exception {
        writeInstalled("2026-12-31-2");
        byte[] before = Files.readAllBytes(pluginsDir.resolve("RadSurvival.jar"));
        byte[] jar = jarWith("SomeOtherPlugin", "2026-12-31-3");
        publish("2026-12-31-3", jar);
        source.checksumText = JarVerifier.sha256(writeTemp(jar)) + "  x.jar\n";

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.Failed.class);
        // 失败原因要把「装到的是什么」说出来，服主才知道自己链到了什么仓库
        assertThat(((UpdateService.Outcome.Failed) outcome).reason())
                .contains("SomeOtherPlugin")
                .contains("不一致");
        // 现场必须没被改动
        assertThat(Files.readAllBytes(pluginsDir.resolve("RadSurvival.jar"))).isEqualTo(before);
        assertThat(pluginsDir.resolve("RadSurvival.jar.bak")).doesNotExist();
    }

    @Test
    @DisplayName("资产名说新版本、jar 内部版本却是旧的 → 拒绝安装（镜像缓存错位）")
    void contentVersionMismatchRejected() throws Exception {
        writeInstalled("2026-12-31-2");
        byte[] jar = jarWith("RadSurvival", "2026-12-30-7"); // 内容比资产名旧
        publish("2026-12-31-3", jar);
        source.checksumText = JarVerifier.sha256(writeTemp(jar)) + "  x.jar\n";

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.Failed.class);
        assertThat(((UpdateService.Outcome.Failed) outcome).reason()).contains("不一致");
    }

    @Test
    @DisplayName("304 NotModified 且本地有 jar → UpToDate，不联网下载")
    void notModified() throws Exception {
        writeInstalled("2026-12-31-2");
        source.nextResult = new ReleaseSource.Result.NotModified();

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.UpToDate.class);
        assertThat(source.downloadCount).isZero();
    }

    @Test
    @DisplayName("网络失败 → Failed，本地文件保持原样")
    void networkFailureLeavesJar() throws Exception {
        writeInstalled("2026-12-31-2");
        byte[] before = Files.readAllBytes(pluginsDir.resolve("RadSurvival.jar"));
        source.downloadError = "连接被重置";
        publish("2026-12-31-3", jarWith("RadSurvival", "2026-12-31-3"));
        source.checksumText = "a".repeat(64);

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.Failed.class);
        assertThat(Files.readAllBytes(pluginsDir.resolve("RadSurvival.jar"))).isEqualTo(before);
    }

    @Test
    @DisplayName("仅检查模式（allowInstall=false）不下载，也不改文件")
    void checkOnlyDoesNotInstall() throws Exception {
        writeInstalled("2026-12-31-2");
        publish("2026-12-31-3", jarWith("RadSurvival", "2026-12-31-3"));

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(false);

        assertThat(source.downloadCount).isZero();
        assertThat(outcome).isInstanceOf(UpdateService.Outcome.UpToDate.class);
    }

    @Test
    @DisplayName("本地版本无法解析 → 跳过自动安装并说明原因（防误覆盖）")
    void unparseableLocalVersionSkips() throws Exception {
        writeInstalled("custom-build-by-admin");
        publish("2026-12-31-3", jarWith("RadSurvival", "2026-12-31-3"));

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.Failed.class);
        assertThat(((UpdateService.Outcome.Failed) outcome).reason()).contains("无法解析");
    }

    @Test
    @DisplayName("草稿发布不安装")
    void draftSkipped() throws Exception {
        writeInstalled("2026-12-31-2");
        String assetName = "RadSurvival-2026-12-31-3.jar";
        source.nextResult = new ReleaseSource.Result.Found(new Release("RadSurvival-2026-12-31-3",
                List.of(new Release.Asset(assetName, "https://example.invalid/x", 1)), true, false), null);

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.Failed.class);
        assertThat(((UpdateService.Outcome.Failed) outcome).reason()).contains("草稿");
    }

    @Test
    @DisplayName("发布里没有合规模板资产 → NoAsset（不瞎选一个 .jar）")
    void noMatchingAsset() throws Exception {
        writeInstalled("2026-12-31-2");
        source.nextResult = new ReleaseSource.Result.Found(new Release("RadSurvival-2026-12-31-3",
                List.of(new Release.Asset("RadSurvival-sources.jar", "https://example.invalid/x", 1)),
                false, false), null);

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.NoAsset.class);
    }

    @Test
    @DisplayName("安装后重复检查 → UpToDate（不会反复重装）")
    void idempotent() throws Exception {
        byte[] jar = jarWith("RadSurvival", "2026-12-31-5");
        publish("2026-12-31-5", jar);
        source.checksumText = JarVerifier.sha256(writeTemp(jar)) + "  x.jar\n";

        UpdateService service = service(UpdaterConfig.defaults());
        assertThat(service.check(true)).isInstanceOf(UpdateService.Outcome.InstalledFresh.class);
        // 第二次：本地版本 == 远端 → UpToDate
        assertThat(service.check(true)).isInstanceOf(UpdateService.Outcome.UpToDate.class);
    }

    @Test
    @DisplayName("304 但本地缺 jar → 丢掉 ETag 重问一次并补装（不能只报「什么都没有」）")
    void notModifiedWithMissingJarReinstalls() throws Exception {
        byte[] jar = jarWith("RadSurvival", "2026-12-31-4");
        String assetName = "RadSurvival-2026-12-31-4.jar";
        source.jarBytes = jar;
        source.checksumText = JarVerifier.sha256(writeTemp(jar)) + "  x.jar\n";
        // 第一次（带 ETag）→ 304；第二次（不带 ETag）→ 完整发布
        source.nextResult = new ReleaseSource.Result.NotModified();
        source.secondResult = new ReleaseSource.Result.Found(new Release("RadSurvival-2026-12-31-4",
                List.of(new Release.Asset(assetName, "https://example.invalid/x", jar.length),
                        new Release.Asset(assetName + ".sha256", "https://example.invalid/s", 64)),
                false, false), "etag-2");

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.InstalledFresh.class);
        assertThat(source.fetchCount).isEqualTo(2);
        assertThat(pluginsDir.resolve("RadSurvival.jar")).exists();
        assertThat(JarVerifier.readIdentity(pluginsDir.resolve("RadSurvival.jar")).version())
                .isEqualTo("2026-12-31-4");
    }

    @Test
    @DisplayName("304 + 缺 jar + 补问也失败 → 明确报错，不假装成功")
    void notModifiedWithMissingJarAndFailingRetry() {
        source.nextResult = new ReleaseSource.Result.NotModified();
        source.secondResult = new ReleaseSource.Result.Failed("网络断了");

        UpdateService.Outcome outcome = service(UpdaterConfig.defaults()).check(true);

        assertThat(outcome).isInstanceOf(UpdateService.Outcome.Failed.class);
        assertThat(((UpdateService.Outcome.Failed) outcome).reason()).contains("网络断了");
        assertThat(pluginsDir.resolve("RadSurvival.jar")).doesNotExist();
    }

    /** 把字节写进临时文件，供计算校验和用。 */
    private Path writeTemp(byte[] bytes) throws IOException {
        Path file = Files.createTempFile(tempDir, "sum", ".bin");
        Files.write(file, bytes);
        return file;
    }
}

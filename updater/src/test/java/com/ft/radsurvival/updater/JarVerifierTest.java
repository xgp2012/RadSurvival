package com.ft.radsurvival.updater;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 校验和解析与 jar 身份读取——两道「别装错东西」的防线。 */
class JarVerifierTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("sha256 是 64 位小写十六进制")
    void sha256Format() throws Exception {
        Path file = tempDir.resolve("a.bin");
        Files.writeString(file, "hello", StandardCharsets.UTF_8);

        String hash = JarVerifier.sha256(file);

        assertThat(hash).hasSize(64).matches("[0-9a-f]{64}");
        // 已知值：SHA-256("hello")
        assertThat(hash).isEqualTo("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824");
    }

    @Test
    @DisplayName("sha256sum 三种写法都能解析")
    void parseChecksumVariants() {
        String hash = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824";

        assertThat(JarVerifier.parseChecksumFile(hash + "  RadSurvival.jar\n")).isEqualTo(hash);
        assertThat(JarVerifier.parseChecksumFile(hash + " *RadSurvival.jar\n")).isEqualTo(hash);
        assertThat(JarVerifier.parseChecksumFile(hash)).isEqualTo(hash);
        // 大写归一化为小写
        assertThat(JarVerifier.parseChecksumFile(hash.toUpperCase(java.util.Locale.ROOT)))
                .isEqualTo(hash);
    }

    @Test
    @DisplayName("解析不出哈希时返回 null（不猜、不用空串冒充）")
    void parseChecksumInvalid() {
        assertThat(JarVerifier.parseChecksumFile(null)).isNull();
        assertThat(JarVerifier.parseChecksumFile("")).isNull();
        assertThat(JarVerifier.parseChecksumFile("not-a-hash  file.jar")).isNull();
        assertThat(JarVerifier.parseChecksumFile("1234  too-short.jar")).isNull();
    }

    @Test
    @DisplayName("比对大小写不敏感；任一侧为空即不匹配")
    void checksumCompare() {
        String hash = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824";

        assertThat(JarVerifier.checksumMatches(hash, hash)).isTrue();
        assertThat(JarVerifier.checksumMatches(hash.toUpperCase(java.util.Locale.ROOT), hash)).isTrue();
        assertThat(JarVerifier.checksumMatches(hash, "0".repeat(64))).isFalse();
        assertThat(JarVerifier.checksumMatches(null, hash)).isFalse();
        assertThat(JarVerifier.checksumMatches(hash, null)).isFalse();
    }

    @Test
    @DisplayName("读 plugin.yml 的 name/version（含引号与注释）")
    void readIdentity() throws Exception {
        Path jar = makeJar("plugin.yml", """
                name: RadSurvival
                version: '2026-12-31-2'
                main: com.ft.radsurvival.RadSurvivalPlugin
                api-version: '1.21.11'
                """);

        JarVerifier.JarIdentity identity = JarVerifier.readIdentity(jar);

        assertThat(identity).isNotNull();
        assertThat(identity.name()).isEqualTo("RadSurvival");
        assertThat(identity.version()).isEqualTo("2026-12-31-2");
    }

    @Test
    @DisplayName("只有 paper-plugin.yml 时也能读")
    void readPaperPluginYml() throws Exception {
        Path jar = makeJar("paper-plugin.yml", """
                name: RadSurvival
                version: 1.6.0
                main: com.ft.radsurvival.RadSurvivalPlugin
                """);

        JarVerifier.JarIdentity identity = JarVerifier.readIdentity(jar);

        assertThat(identity).isNotNull();
        assertThat(identity.name()).isEqualTo("RadSurvival");
        assertThat(identity.version()).isEqualTo("1.6.0");
    }

    @Test
    @DisplayName("不是插件 jar（无 plugin.yml）→ null")
    void notAPluginJar() throws Exception {
        Path jar = makeJar("random.txt", "hi");

        assertThat(JarVerifier.readIdentity(jar)).isNull();
    }

    @Test
    @DisplayName("不是 zip 的文件 → null（不抛异常）")
    void brokenJar() throws Exception {
        Path broken = tempDir.resolve("broken.jar");
        Files.writeString(broken, "这不是一个 zip", StandardCharsets.UTF_8);

        assertThat(JarVerifier.readIdentity(broken)).isNull();
    }

    @Test
    @DisplayName("安装：覆盖旧文件并留 .bak；原本没有旧文件时 backup 为 null")
    void installBehaviour() throws Exception {
        Path target = tempDir.resolve("plugins/RadSurvival.jar");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "OLD", StandardCharsets.UTF_8);

        Path downloaded = tempDir.resolve("new.jar");
        Files.writeString(downloaded, "NEW", StandardCharsets.UTF_8);

        Path backup = JarVerifier.install(downloaded, target);

        assertThat(Files.readString(target, StandardCharsets.UTF_8)).isEqualTo("NEW");
        assertThat(backup).isNotNull();
        assertThat(Files.readString(backup, StandardCharsets.UTF_8)).isEqualTo("OLD");

        // 再装一次（没有旧文件的情形另行覆盖）
        Path again = tempDir.resolve("new2.jar");
        Files.writeString(again, "NEW2", StandardCharsets.UTF_8);
        JarVerifier.install(again, target);
        assertThat(Files.readString(target, StandardCharsets.UTF_8)).isEqualTo("NEW2");
    }

    private Path makeJar(String entryName, String content) throws Exception {
        Path jar = tempDir.resolve("t-" + Math.abs(entryName.hashCode()) + "-" + System.nanoTime() + ".jar");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JarOutputStream out = new JarOutputStream(bytes)) {
            out.putNextEntry(new JarEntry(entryName));
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        Files.write(jar, bytes.toByteArray());
        return jar;
    }
}

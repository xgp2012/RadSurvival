package com.ft.radsurvival.updater;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

/**
 * 安装前的两道验证：**校验和** 与 **jar 身份**。
 *
 * <p>两者缺一不可，因为防的是不同的故障：</p>
 * <ul>
 *   <li><b>校验和</b>防「文件不完整」：代理截断、磁盘写满、连接中断都会产出一个
 *       大小正常但内容损坏的 jar。这类 jar 装进 plugins/ 之后，服务端启动时报
 *       {@code InvalidPluginException} 或 {@code ZipException}，而服主第一反应是「更新器坏了」。</li>
 *   <li><b>jar 身份</b>防「装错东西」：仓库改名、资产被换成别的东西、或者自己手滑把
 *       源码包放进了 release。只认 {@code plugin.yml} 里的 {@code name} 与 {@code version}。</li>
 * </ul>
 */
public final class JarVerifier {

    private JarVerifier() {
    }

    /** 计算结果（小写十六进制）。 */
    public static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 SHA-256", e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * 从 {@code sha256sum} 风格的文件内容里取出哈希值。
     *
     * <p>兼容三种常见写法：{@code <hash>  <name>}、{@code <hash> *<name>}、只有 {@code <hash>}。</p>
     *
     * @return 取不到合法 64 位十六进制时返回 {@code null}
     */
    public static String parseChecksumFile(String content) {
        if (content == null) {
            return null;
        }
        for (String line : content.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String first = trimmed.split("\\s+")[0];
            if (first.length() == 64 && first.chars().allMatch(JarVerifier::isHexDigit)) {
                return first.toLowerCase(java.util.Locale.ROOT);
            }
        }
        return null;
    }

    private static boolean isHexDigit(int c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    /**
     * 校验和比对。两边都归一化为小写；任一为空即视为不匹配（保守）。
     */
    public static boolean checksumMatches(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return expected.trim().equalsIgnoreCase(actual.trim());
    }

    /** jar 的身份证信息。 */
    public record JarIdentity(String name, String version) { }

    /**
     * 读 jar 里 {@code plugin.yml} / {@code paper-plugin.yml} 的 {@code name} 与 {@code version}。
     *
     * <p><b>只做行级解析，不引 YAML 库</b>：这两个字段在文件顶层，且都是 {@code key: value}。
     * 解析失败返回 {@code null}——宁可让调用方报「无法确认这是谁」，也不要猜。</p>
     */
    public static JarIdentity readIdentity(Path jar) {
        for (String entryName : new String[] {"plugin.yml", "paper-plugin.yml"}) {
            try (JarFile jarFile = new JarFile(jar.toFile())) {
                ZipEntry entry = jarFile.getEntry(entryName);
                if (entry == null) {
                    continue;
                }
                String text;
                try (InputStream in = jarFile.getInputStream(entry)) {
                    text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                String name = topLevelValue(text, "name");
                String version = topLevelValue(text, "version");
                if (name != null) {
                    return new JarIdentity(name, version);
                }
            } catch (IOException e) {
                return null;
            }
        }
        return null;
    }

    /** 只在顶层（不缩进、非注释）找 {@code key: value}。 */
    private static String topLevelValue(String yaml, String key) {
        for (String line : yaml.split("\\R")) {
            if (line.isEmpty() || Character.isWhitespace(line.charAt(0)) || line.startsWith("#")) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            if (!line.substring(0, colon).trim().equals(key)) {
                continue;
            }
            String value = line.substring(colon + 1).trim();
            if (value.length() >= 2) {
                char first = value.charAt(0);
                char last = value.charAt(value.length() - 1);
                if ((first == '\'' && last == '\'') || (first == '"' && last == '"')) {
                    value = value.substring(1, value.length() - 1);
                }
            }
            return value;
        }
        return null;
    }

    /**
     * 把下载好的临时文件原子地放到目标位置。
     *
     * <p><b>为什么必须原子</b>：服务端在运行时会读 {@code plugins/} 下的 jar；
     * 直接覆盖会让别的进程看到「半个 jar」。这里先写同目录临时文件，再
     * {@code ATOMIC_MOVE} 覆盖，并保留一份 {@code .bak} 便于回滚。</p>
     *
     * @return 旧文件备份路径（原本没有旧文件时为 {@code null}）
     */
    public static Path install(Path downloaded, Path target) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path backup = null;
        if (Files.exists(target)) {
            backup = target.resolveSibling(target.getFileName() + ".bak");
            Files.move(target, backup, StandardCopyOption.REPLACE_EXISTING);
        }
        try {
            Files.move(downloaded, target, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            // 跨卷/文件系统不支持原子移动时的退路：普通移动仍然是「要么没有、要么完整」
            Files.move(downloaded, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            if (backup != null && !Files.exists(target)) {
                Files.move(backup, target, StandardCopyOption.REPLACE_EXISTING);
            }
            throw e;
        }
        return backup;
    }
}

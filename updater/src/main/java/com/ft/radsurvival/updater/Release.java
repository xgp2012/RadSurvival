package com.ft.radsurvival.updater;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 一次 GitHub Release 的最小投影（只保留更新器用得到的字段）。
 *
 * @param tag       发布名，如 {@code RadSurvival-2026-12-31-2}
 * @param assets    资产列表
 * @param draft     是否为草稿（草稿不该被自动安装）
 * @param prerelease 是否为预发布
 */
public record Release(String tag, List<Asset> assets, boolean draft, boolean prerelease) {

    /**
     * 单个发布资产。
     *
     * @param name               文件名，如 {@code RadSurvival-2026-12-31-2.jar}
     * @param downloadUrl        下载地址
     * @param size               字节数（-1 表示未知）
     */
    public record Asset(String name, String downloadUrl, long size) {

        /** 是否是校验和资产（{@code xxx.jar.sha256}）。 */
        public boolean isChecksum() {
            return name.toLowerCase(Locale.ROOT).endsWith(".sha256");
        }
    }

    public Release {
        assets = List.copyOf(assets);
    }

    /** 可自动安装的发布：排除草稿；预发布保留（作者用预发布测试时也应能更新）。 */
    public boolean installable() {
        return !draft;
    }

    /**
     * 选出本体 jar 资产：{@code 名字形如 RadSurvival-<版本>.jar} 且不是 {@code .sha256}。
     *
     * <p>用「名字 + 版本可解析」双条件，而不是只看后缀——发布里若同时有
     * sources/javadoc 之类的东西，只按 {@code .jar} 匹配会选错。</p>
     */
    public Optional<Asset> mainJar() {
        return assets.stream()
                .filter(a -> !a.isChecksum())
                .filter(a -> ReleaseVersion.fromAssetName(a.name()) != null)
                .findFirst();
    }

    /**
     * 取与给定 jar 配套的校验和资产。
     *
     * <p>兼容两种命名：{@code <jar>.sha256}（本仓库 CI 的写法）与 {@code <jar 去 .jar>.sha256}。</p>
     */
    public Optional<Asset> checksumFor(Asset jar) {
        String exact = jar.name() + ".sha256";
        String base = jar.name().toLowerCase(Locale.ROOT).endsWith(".jar")
                ? jar.name().substring(0, jar.name().length() - 4) + ".sha256"
                : jar.name() + ".sha256";
        return assets.stream()
                .filter(Asset::isChecksum)
                .filter(a -> a.name().equalsIgnoreCase(exact) || a.name().equalsIgnoreCase(base))
                .findFirst();
    }

    /** 从发布名解析版本，交由调用方决定「解析失败怎么办」。 */
    public ReleaseVersion version() {
        return ReleaseVersion.parse(tag);
    }
}

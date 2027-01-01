package com.ft.radsurvival.updater;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 发布来源抽象。
 *
 * <p><b>为什么要接口</b>：更新器的判定逻辑（要不要装、装哪个资产）是纯逻辑，
 * 但真实来源要联网。抽出接口后，判定逻辑可以对着「假发布」跑单测，
 * 而网络那一侧只剩「发请求 + 解析 JSON」这一点点不会错的胶水。</p>
 */
public interface ReleaseSource {

    /** 一次「查最新发布」的结果。 */
    sealed interface Result {

        /** 查到发布。 */
        record Found(Release release, String etag) implements Result { }

        /** 服务端说「没变化」（304 / ETag 命中）。 */
        record NotModified() implements Result { }

        /** 失败：网络、HTTP 状态、解析异常等。已带上人类可读原因。 */
        record Failed(String reason) implements Result { }
    }

    /** 查询最新发布。{@code etag} 为上次的 ETag（可为 null），用于条件请求省额度。 */
    Result fetchLatest(String etag) throws IOException, InterruptedException;

    /** 下载一个小文件（校验和）为文本。 */
    String downloadText(String url) throws IOException, InterruptedException;

    /** 下载二进制到给定路径。 */
    void downloadTo(String url, java.nio.file.Path target) throws IOException, InterruptedException;

    /**
     * 基于 {@link HttpClient} 的 GitHub 实现。
     *
     * <p>只依赖 JDK 自带 HTTP 客户端 + shade 进来的 Gson，不引任何第三方 HTTP 库。</p>
     */
    final class Github implements ReleaseSource {

        private static final String API = "https://api.github.com/repos/";
        private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);
        private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

        private final String repo;
        private final String token;
        private final HttpClient client;
        private final com.google.gson.Gson gson = new com.google.gson.Gson();

        public Github(String repo, String token) {
            this.repo = repo;
            this.token = token == null ? "" : token.trim();
            this.client = HttpClient.newBuilder()
                    .connectTimeout(CONNECT_TIMEOUT)
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();
        }

        @Override
        public Result fetchLatest(String etag) throws IOException, InterruptedException {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(API + repo + "/releases/latest"))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "RadSurvivalUpdater")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .GET();
            if (etag != null && !etag.isBlank()) {
                builder.header("If-None-Match", etag);
            }
            if (!token.isEmpty()) {
                builder.header("Authorization", "Bearer " + token);
            }

            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            if (response.statusCode() == 304) {
                return new Result.NotModified();
            }
            if (response.statusCode() != 200) {
                return new Result.Failed(describeStatus(response.statusCode(), response.body()));
            }

            Release release = parseRelease(response.body());
            if (release == null) {
                return new Result.Failed("GitHub 返回的 JSON 无法解析为发布信息");
            }
            String newEtag = response.headers().firstValue("ETag").orElse(null);
            return new Result.Found(release, newEtag);
        }

        /** 把「403 限额」「404 仓库不存在」翻成人话——这两条占了实际故障的绝大多数。 */
        private String describeStatus(int status, String body) {
            String snippet = body == null ? "" : body.strip();
            if (snippet.length() > 200) {
                snippet = snippet.substring(0, 200) + "…";
            }
            return switch (status) {
                case 403, 429 -> "GitHub 拒绝访问（HTTP " + status + "），多半是 API 限额用尽；"
                        + "配置 github-token 可把 60 次/小时提升到 5000 次/小时。原始响应：" + snippet;
                case 404 -> "仓库或发布不存在（HTTP 404）：" + repo + "。请检查 config.yml 的 repo。";
                default -> "HTTP " + status + "：" + snippet;
            };
        }

        /** 解析 GitHub 的 release JSON；只看需要的四个字段。 */
        Release parseRelease(String json) {
            try {
                com.google.gson.JsonObject root =
                        com.google.gson.JsonParser.parseString(json).getAsJsonObject();
                String tag = optString(root, "tag_name");
                if (tag == null || tag.isBlank()) {
                    tag = optString(root, "name");
                }
                if (tag == null) {
                    return null;
                }
                boolean draft = optBool(root, "draft");
                boolean prerelease = optBool(root, "prerelease");

                List<Release.Asset> assets = new ArrayList<>();
                if (root.has("assets") && root.get("assets").isJsonArray()) {
                    for (com.google.gson.JsonElement element : root.getAsJsonArray("assets")) {
                        if (!element.isJsonObject()) {
                            continue;
                        }
                        com.google.gson.JsonObject asset = element.getAsJsonObject();
                        String name = optString(asset, "name");
                        String url = optString(asset, "browser_download_url");
                        if (name == null || url == null) {
                            continue;
                        }
                        long size = asset.has("size") && asset.get("size").isJsonPrimitive()
                                ? asset.get("size").getAsLong() : -1L;
                        assets.add(new Release.Asset(name, url, size));
                    }
                }
                return new Release(tag, assets, draft, prerelease);
            } catch (RuntimeException e) {
                return null;
            }
        }

        private static String optString(com.google.gson.JsonObject object, String key) {
            return object.has(key) && object.get(key).isJsonPrimitive()
                    ? object.get(key).getAsString() : null;
        }

        private static boolean optBool(com.google.gson.JsonObject object, String key) {
            try {
                return object.has(key) && object.get(key).getAsBoolean();
            } catch (RuntimeException e) {
                return false;
            }
        }

        @Override
        public String downloadText(String url) throws IOException, InterruptedException {
            HttpRequest.Builder builder = request(url);
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IOException("下载校验和失败：HTTP " + response.statusCode() + " " + url);
            }
            return response.body();
        }

        @Override
        public void downloadTo(String url, java.nio.file.Path target) throws IOException, InterruptedException {
            // 资产下载是后台任务，慢链路（海外 VPS 拉 GitHub）上 120s 不够：
            // 实测本机正常 40s 能下完 1.8 MB，网络抖动时 122s 直接超时。
            // 给 5 分钟并重试一次——更新器不该因为一次超时就放弃整个周期。
            IOException last = null;
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    HttpRequest.Builder builder = request(url);
                    HttpResponse<java.nio.file.Path> response = client.send(builder.build(),
                            HttpResponse.BodyHandlers.ofFile(target));
                    if (response.statusCode() != 200) {
                        throw new IOException("下载失败：HTTP " + response.statusCode() + " " + url);
                    }
                    return;
                } catch (IOException e) {
                    last = e;
                    java.nio.file.Files.deleteIfExists(target);
                    if (attempt == 1) {
                        Thread.sleep(3_000L);
                    }
                }
            }
            throw last == null ? new IOException("下载失败") : last;
        }

        private HttpRequest.Builder request(String url) {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(300))
                    .header("User-Agent", "RadSurvivalUpdater")
                    .GET();
            if (!token.isEmpty()) {
                // 资产下载走 github.com / objects.githubusercontent.com，带 token 反而可能 403，
                // 因此这里**不**加 Authorization，仅用于 api.github.com 的元数据请求。
                builder.header("Accept", "application/octet-stream");
            }
            return builder;
        }
    }

    /** 只用于「拿不到来源时」的占位实现，让调用方不必到处判空。 */
    static ReleaseSource unavailable(String reason) {
        return new ReleaseSource() {
            @Override
            public Result fetchLatest(String etag) {
                return new Result.Failed(reason);
            }

            @Override
            public String downloadText(String url) throws IOException {
                throw new IOException(reason);
            }

            @Override
            public void downloadTo(String url, java.nio.file.Path target) throws IOException {
                throw new IOException(reason);
            }
        };
    }

    /** 便于测试/诊断：把可选结果转成字符串（不打印 token）。 */
    static String describe(Optional<Release> release) {
        return release.map(r -> r.tag() + "（资产 " + r.assets().size() + " 个）").orElse("<无>");
    }
}

package com.dhu.courseselection.importer;

import org.jsoup.Jsoup;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

record PublicCurriculumSource(String id, URI uri) {
    private static final int MAX_BYTES = 20 * 1024 * 1024;
    private static final Set<Integer> REDIRECT_STATUSES = Set.of(301, 302, 303, 307, 308);
    private static final Map<String, Set<String>> SOURCE_HOSTS = Map.of(
            "dhu-public-plans", Set.of("xxgk.dhu.edu.cn"),
            "dhu-selection-handbook", Set.of("jw.dhu.edu.cn")
    );

    PublicCurriculumSource {
        requirePublicUrl(id, uri);
    }

    Document fetch() throws IOException {
        URI address = uri;
        for (int redirects = 0; redirects <= 3; redirects++) {
            var response = Jsoup.connect(address.toString())
                    .userAgent("DHU-Curriculum-Importer/1.0 (public course project)")
                    .timeout(30_000)
                    .maxBodySize(MAX_BYTES + 1)
                    .ignoreContentType(true)
                    .ignoreHttpErrors(true)
                    .followRedirects(false)
                    .execute();
            try (InputStream input = response.bodyStream()) {
                if (REDIRECT_STATUSES.contains(response.statusCode())) {
                    String target = response.header("Location");
                    if (target == null || target.isBlank()) {
                        throw new IOException("Redirect has no Location");
                    }
                    address = address.resolve(target);
                    requirePublicUrl(id, address);
                    continue;
                }
                if (response.statusCode() != 200) {
                    throw new IOException("Public source returned HTTP " + response.statusCode());
                }
                byte[] bytes = input.readNBytes(MAX_BYTES + 1);
                requireWithinLimit(bytes);
                return new Document(this, Instant.now(), SourceFormat.detect(bytes, response.contentType()), bytes);
            }
        }
        throw new IOException("Too many public source redirects");
    }

    Document read(Path file, Instant fetchedAt) throws IOException {
        byte[] bytes;
        try (InputStream input = Files.newInputStream(file)) {
            bytes = input.readNBytes(MAX_BYTES + 1);
        }
        requireWithinLimit(bytes);
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        String contentType = name.endsWith(".html") || name.endsWith(".htm") ? "text/html" : "";
        return new Document(this, fetchedAt, SourceFormat.detect(bytes, contentType), bytes);
    }

    private static void requireWithinLimit(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES) {
            throw new IOException("Public source exceeds the 20 MiB limit");
        }
    }

    private static void requirePublicUrl(String id, URI uri) {
        var hosts = SOURCE_HOSTS.get(id);
        String host = uri.getHost();
        String path = uri.getPath();
        if (hosts == null || host == null || !hosts.contains(host.toLowerCase(Locale.ROOT))
                || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getQuery() != null
                || uri.getFragment() != null || path == null || path.isBlank()) {
            throw new IllegalArgumentException("Source URL must be a public HTTPS address for the declared source");
        }
    }

    enum SourceFormat {
        PDF("pdf"), HTML("html");

        final String extension;

        SourceFormat(String extension) {
            this.extension = extension;
        }

        static SourceFormat detect(byte[] bytes, String contentType) throws IOException {
            if (bytes.length >= 5 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D'
                    && bytes[3] == 'F' && bytes[4] == '-') {
                return PDF;
            }
            if (bytes.length > 0 && contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("text/html")) {
                return HTML;
            }
            throw new IOException("Expected a public PDF or HTML document");
        }
    }

    record Document(PublicCurriculumSource source, Instant fetchedAt, SourceFormat format, byte[] bytes) {
    }
}

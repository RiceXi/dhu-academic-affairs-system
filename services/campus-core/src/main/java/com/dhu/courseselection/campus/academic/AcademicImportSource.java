package com.dhu.courseselection.campus.academic;

import java.net.URI;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.function.BiConsumer;

final class AcademicImportSource {
    private AcademicImportSource() {
    }

    static CurriculumPlan.Source normalize(CurriculumPlan.Source source, BiConsumer<String, String> review) {
        String fetchedAt = source.fetchedAt();
        try {
            fetchedAt = Instant.parse(fetchedAt).toString();
        } catch (DateTimeParseException invalid) {
            review.accept("source.fetchedAt", "INVALID_SOURCE_TIME");
        }
        if (!stableUrl(source)) review.accept("source.sourceUrl", "INVALID_SOURCE_URL");
        if (!source.rawFileId().matches("[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*")
                || Arrays.stream(source.rawFileId().split("/")).anyMatch(part -> part.equals("..") || part.equals("."))) {
            review.accept("source.rawFileId", "INVALID_RAW_FILE_ID");
        }
        return new CurriculumPlan.Source(source.sourceId(), source.sourceUrl(), fetchedAt, source.contentHash(),
                source.parserVersion(), source.rawFileId());
    }

    private static boolean stableUrl(CurriculumPlan.Source source) {
        String url = source.sourceUrl();
        if (url.matches("urn:dhu:manual-csv:[0-9a-f]{64}")) return source.sourceId().equals("manual-csv");
        try {
            URI uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}

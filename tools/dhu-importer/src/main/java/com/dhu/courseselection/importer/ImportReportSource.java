package com.dhu.courseselection.importer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

final class ImportReportSource {
    private static final int MAX_RAW_BYTES = 20 * 1024 * 1024;

    private ImportReportSource() {
    }

    static CurriculumImport.Provenance html(OfferingImportCommand.Preview preview, Path data, String rawFileId)
            throws IOException {
        var source = new CurriculumImport.Provenance(preview.sourceId(), preview.sourceUrl(), preview.fetchedAt(),
                preview.contentHash(), preview.parserVersion(), rawFileId);
        verifyRaw(data, source);
        return source;
    }

    static void verifyRaw(Path data, CurriculumImport.Provenance source) throws IOException {
        String rawFileId = source.rawFileId();
        if (rawFileId == null || !rawFileId.matches("[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*")
                || Arrays.stream(rawFileId.split("/")).anyMatch(part -> part.equals(".") || part.equals(".."))) {
            throw new IllegalArgumentException("Raw file ID must be relative to the raw data directory");
        }
        Path rawRoot = data.resolve("raw").toRealPath();
        Path raw = rawRoot.resolve(rawFileId).toRealPath();
        if (!raw.startsWith(rawRoot) || !Files.isRegularFile(raw)) {
            throw new IllegalArgumentException("Expected a file under the raw data directory");
        }
        try (var input = Files.newInputStream(raw)) {
            byte[] bytes = input.readNBytes(MAX_RAW_BYTES + 1);
            if (bytes.length > MAX_RAW_BYTES || !CurriculumImport.sha256(bytes).equals(source.contentHash())) {
                throw new IllegalArgumentException("Raw file does not match the hash in the preview");
            }
        }
    }
}

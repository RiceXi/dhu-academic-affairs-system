package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class OfferingImportCommand {
    private static final int MAX_BYTES = 20 * 1024 * 1024;
    private static final String PARSER_VERSION = "t08-3";
    private static final String SOURCE_URL = "https://jwgl.dhu.edu.cn/dhu/PublicQuery/toPage";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> OPTIONS = Set.of(
            "--file", "--term", "--fetched-at", "--data-dir", "--scope", "--complete", "--compare-to"
    );

    private OfferingImportCommand() {
    }

    static void run(String[] args) throws IOException {
        var options = CurriculumImportCommand.parse(args, OPTIONS);
        String term = CurriculumRows.clean(CurriculumImportCommand.require(options, "--term")).toUpperCase(Locale.ROOT);
        if (!term.matches("[A-Z0-9][A-Z0-9._-]{0,39}")) {
            throw new IllegalArgumentException("--term must use a T05 academic term code");
        }
        String scope = options.getOrDefault("--scope", "").strip().toLowerCase(Locale.ROOT);
        if (!scope.isEmpty() && !scope.matches("[a-z0-9][a-z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("--scope must be a stable identifier of at most 64 characters");
        }
        var completeFor = coverage(options.get("--complete"));
        if (!completeFor.isEmpty() && scope.isEmpty()) {
            throw new IllegalArgumentException("--complete requires an explicit --scope");
        }
        var fetchedAt = CurriculumImportCommand.parseFetchedAt(CurriculumImportCommand.require(options, "--fetched-at"));
        Path file = Path.of(CurriculumImportCommand.require(options, "--file"));
        byte[] input = readHtml(file);
        Path data = Path.of(options.getOrDefault("--data-dir", "data")).toAbsolutePath();
        var previous = options.containsKey("--compare-to") ? readPreview(Path.of(options.get("--compare-to"))) : null;

        String contentHash = CurriculumImport.sha256(input);
        String batchId = CurriculumImport.sha256(JSON.writeValueAsBytes(List.of(
                SOURCE_URL, PARSER_VERSION, term, scope, completeFor, contentHash,
                scope.isEmpty() ? "" : fetchedAt.toString()
        )));
        Path output = data.resolve("reports/dhu").resolve(batchId).resolve("offering-preview.json");
        var current = writePreview(output, batchId, term, scope, completeFor, fetchedAt, contentHash, input);
        if (previous != null) {
            var difference = OfferingSnapshotDiff.compare(previous, current);
            Path diffFile = output.resolveSibling("offering-diff-from-" + previous.batchId() + ".json");
            CurriculumImport.writeAtomically(diffFile, temporary -> JSON.writerWithDefaultPrettyPrinter()
                    .writeValue(temporary.toFile(), difference));
            System.out.printf("%s | catalog=%s | classes=%s%n", diffFile, counts(difference.catalog()),
                    counts(difference.classes()));
        }
    }

    private static List<HtmlOfferingParser.Dataset> coverage(String value) {
        return switch (value) {
            case null -> List.of();
            case "catalog" -> List.of(HtmlOfferingParser.Dataset.CATALOG);
            case "classes" -> List.of(HtmlOfferingParser.Dataset.CLASSES);
            case "both" -> List.of(HtmlOfferingParser.Dataset.CATALOG, HtmlOfferingParser.Dataset.CLASSES);
            default -> throw new IllegalArgumentException("--complete must be catalog, classes or both");
        };
    }

    private static byte[] readHtml(Path file) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!name.endsWith(".html") && !name.endsWith(".htm")) {
            throw new IllegalArgumentException("--file must be a locally prepared HTML export");
        }
        byte[] input;
        try (var stream = Files.newInputStream(file)) {
            input = stream.readNBytes(MAX_BYTES + 1);
        }
        if (input.length == 0 || input.length > MAX_BYTES) {
            throw new IllegalArgumentException("Input HTML must be between 1 byte and 20 MiB");
        }
        return input;
    }

    private static Preview writePreview(Path output, String batchId, String term, String scope,
                                        List<HtmlOfferingParser.Dataset> completeFor, Instant fetchedAt,
                                        String contentHash, byte[] input) throws IOException {
        Files.createDirectories(output.getParent());
        try (var channel = FileChannel.open(output.resolveSibling(".lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE); var lock = channel.lock()) {
            if (Files.isRegularFile(output)) {
                System.out.printf("%s | reused=true%n", output);
                return readPreview(output);
            }
            var result = new HtmlOfferingParser().parse(input, term);
            var preview = new Preview(batchId, "dhu-public-query-export", SOURCE_URL, fetchedAt.toString(), contentHash,
                    PARSER_VERSION, term, scope, completeFor, result);
            CurriculumImport.writeAtomically(output, temporary -> JSON.writerWithDefaultPrettyPrinter()
                    .writeValue(temporary.toFile(), preview));
            System.out.printf("%s | catalog=%d | classes=%d | review=%d%n",
                    output, result.catalog().size(), result.classes().size(), result.reviewItems().size());
            return preview;
        }
    }

    static Preview readPreview(Path path) throws IOException {
        Preview preview = JSON.readValue(path.toFile(), Preview.class);
        if (preview == null || preview.batchId() == null || !preview.batchId().matches("[0-9a-f]{64}")
                || preview.sourceId() == null || preview.sourceUrl() == null || preview.term() == null
                || preview.fetchedAt() == null || preview.result() == null
                || preview.result().catalog() == null || preview.result().classes() == null
                || preview.result().reviewItems() == null) {
            throw new IllegalArgumentException("Expected an offering-preview.json report produced by the importer");
        }
        return preview;
    }

    private static String counts(OfferingSnapshotDiff.Changes<?> changes) {
        return "+%d ~%d -%d missing=%d".formatted(changes.added().size(), changes.modified().size(),
                changes.removed().size(), changes.unconfirmedMissing());
    }

    record Preview(String batchId, String sourceId, String sourceUrl, String fetchedAt, String contentHash,
                   String parserVersion, String term, String scope, List<HtmlOfferingParser.Dataset> completeFor,
                   HtmlOfferingParser.Result result) {
        Preview {
            scope = scope == null ? "" : scope;
            completeFor = completeFor == null ? List.of() : List.copyOf(completeFor);
        }
    }
}

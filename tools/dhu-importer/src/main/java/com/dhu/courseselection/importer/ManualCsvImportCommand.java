package com.dhu.courseselection.importer;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static com.dhu.courseselection.importer.CurriculumImportCommand.require;

final class ManualCsvImportCommand {
    private static final String SOURCE_ID = "manual-csv";
    private static final String PARSER_VERSION = "t09-3";
    private static final int MAX_INPUT_BYTES = 20 * 1024 * 1024;
    private static final int MAX_MAPPING_BYTES = 64 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final Set<String> OPTIONS = Set.of(
            "--file", "--dataset", "--term", "--fetched-at", "--data-dir", "--mapping", "--source-url"
    );

    private ManualCsvImportCommand() {
    }

    static void run(String[] args) throws IOException {
        var options = CurriculumImportCommand.parse(args, OPTIONS);
        var dataset = dataset(require(options, "--dataset"));
        String term = term(dataset, options.get("--term"));
        String fetchedAt = CurriculumImportCommand.parseFetchedAt(require(options, "--fetched-at")).toString();
        String sourceUrl = sourceUrl(options.get("--source-url"));
        Path input = Path.of(require(options, "--file"));
        if (!input.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv")) {
            throw new IllegalArgumentException("--file must be a local CSV file");
        }
        byte[] bytes = read(input, MAX_INPUT_BYTES);
        Map<String, String> mapping = mapping(options.get("--mapping"));
        Path data = Path.of(options.getOrDefault("--data-dir", "data")).toAbsolutePath();

        String contentHash = CurriculumImport.sha256(bytes);
        String batchId = CurriculumImport.sha256(JSON.writeValueAsBytes(
                List.of(SOURCE_ID, sourceUrl, PARSER_VERSION, dataset, term, mapping, contentHash)));
        String rawFileId = "dhu/" + SOURCE_ID + "/" + contentHash + ".csv";
        var source = new CurriculumImport.Provenance(SOURCE_ID,
                sourceUrl.isEmpty() ? "urn:dhu:manual-csv:" + batchId : sourceUrl,
                fetchedAt, contentHash, PARSER_VERSION, rawFileId);
        Path reportFile = data.resolve("reports/dhu").resolve(batchId).resolve("csv-preview.json");
        Path raw = data.resolve("raw").resolve(rawFileId);

        Files.createDirectories(reportFile.getParent());
        try (var channel = FileChannel.open(reportFile.resolveSibling(".lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE); var lock = channel.lock()) {
            if (!Files.isRegularFile(raw)) {
                CurriculumImport.writeAtomically(raw, temporary -> Files.write(temporary, bytes));
            }
            if (Files.isRegularFile(reportFile)) {
                System.out.printf("%s | reused=true%n", reportFile);
                return;
            }
            var preview = ManualCsvRows.validate(bytes, dataset, term, mapping);
            var rejected = preview.reviews().stream()
                    .sorted(Comparator.comparing(ManualCsvRows.Review::line, Comparator.nullsFirst(Integer::compareTo)))
                    .toList();
            var report = new Report(batchId, source, dataset.name().toLowerCase(Locale.ROOT),
                    term.isEmpty() ? null : term, mapping, rejected.isEmpty() ? "STAGED" : "REVIEW_REQUIRED",
                    preview.records().size(), rejected.size(), preview.records(), rejected);
            CurriculumImport.writeAtomically(reportFile, temporary -> JSON.writerWithDefaultPrettyPrinter()
                    .writeValue(temporary.toFile(), report));
            System.out.printf("%s | rows=%d | review=%d | reused=false%n",
                    reportFile, report.acceptedRows(), report.reviewItems());
        }
    }

    private static ManualCsvRows.Dataset dataset(String value) {
        return switch (value) {
            case "curriculum" -> ManualCsvRows.Dataset.CURRICULUM;
            case "catalog" -> ManualCsvRows.Dataset.CATALOG;
            case "classes" -> ManualCsvRows.Dataset.CLASSES;
            default -> throw new IllegalArgumentException("--dataset must be curriculum, catalog or classes");
        };
    }

    private static String term(ManualCsvRows.Dataset dataset, String value) {
        if (dataset == ManualCsvRows.Dataset.CURRICULUM) {
            if (value != null) throw new IllegalArgumentException("--term applies to catalog and classes only");
            return "";
        }
        String term = CurriculumRows.clean(value).toUpperCase(Locale.ROOT);
        if (!term.matches("[A-Z0-9][A-Z0-9._-]{0,39}")) {
            throw new IllegalArgumentException("--term must use a T05 academic term code");
        }
        return term;
    }

    private static String sourceUrl(String value) {
        if (value == null) return "";
        URI uri = URI.create(value);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("--source-url must be a stable HTTPS URL without query parameters");
        }
        return uri.normalize().toASCIIString();
    }

    private static byte[] read(Path path, int maxBytes) throws IOException {
        try (var stream = Files.newInputStream(path)) {
            byte[] bytes = stream.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) throw new IllegalArgumentException("Input file exceeds the maximum size");
            return bytes;
        }
    }

    private static Map<String, String> mapping(String file) throws IOException {
        if (file == null) return Map.of();
        var input = JSON.readValue(read(Path.of(file), MAX_MAPPING_BYTES), new TypeReference<Map<String, String>>() {});
        if (input == null) throw new IllegalArgumentException("--mapping must be a JSON object");
        Map<String, String> columns = new TreeMap<>();
        for (var entry : input.entrySet()) {
            String header = CurriculumRows.clean(entry.getKey());
            String target = CurriculumRows.clean(entry.getValue());
            if (header.isEmpty() || target.isEmpty() || columns.putIfAbsent(header, target) != null) {
                throw new IllegalArgumentException("--mapping must have unique, non-empty headers and targets");
            }
        }
        return columns;
    }

    private record Report(String batchId, CurriculumImport.Provenance source, String dataset, String effectiveTerm,
                          Map<String, String> mapping, String status, int acceptedRows, int reviewItems,
                          List<?> records, List<ManualCsvRows.Review> rejectedRecords) {
    }
}

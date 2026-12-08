package com.dhu.courseselection.importer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

import static com.dhu.courseselection.importer.CurriculumImportCommand.require;

final class CatalogBatchCommand {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> OPTIONS = Set.of("--report", "--raw-file-id", "--reviewed-codes", "--data-dir");

    private CatalogBatchCommand() {
    }

    static void run(String[] args) throws IOException {
        var options = CurriculumImportCommand.parse(args, OPTIONS);
        Path report = Path.of(require(options, "--report"));
        Path data = Path.of(options.getOrDefault("--data-dir", "data")).toAbsolutePath();
        Batch batch = switch (report.getFileName().toString()) {
            case "offering-preview.json" -> html(report, data, require(options, "--raw-file-id"));
            case "csv-preview.json" -> {
                if (options.containsKey("--raw-file-id")) {
                    throw new IllegalArgumentException("The CSV report already specifies its raw file ID");
                }
                yield csv(report, data);
            }
            default -> throw new IllegalArgumentException("Expected an offering-preview.json or catalog csv-preview.json");
        };
        if (!batch.id().matches("[0-9a-f]{64}") || !batch.term().matches("[A-Z0-9][A-Z0-9._-]{0,39}")) {
            throw new IllegalArgumentException("Report batch ID or term is invalid");
        }
        String reviewedFile = options.get("--reviewed-codes");
        if (batch.reviewItems() > 0 && reviewedFile == null) {
            throw new IllegalArgumentException("Expected --reviewed-codes when the preview has review items");
        }
        var available = new TreeMap<String, HtmlOfferingParser.Course>();
        for (var course : batch.courses()) {
            if (available.putIfAbsent(course.courseCode(), course) != null) {
                throw new IllegalArgumentException("Catalog preview contains duplicate course codes");
            }
        }
        var chosen = reviewedFile == null ? List.copyOf(available.values()) : reviewedCourses(available, Path.of(reviewedFile));
        if (chosen.isEmpty() || chosen.size() > 5000 || chosen.stream().anyMatch(course ->
                !CurriculumRows.courseCode(course.courseCode()) || course.courseName().isBlank()
                        || course.courseName().length() > 200 || course.department().isBlank()
                        || course.department().length() > 200 || course.credits() == null)) {
            throw new IllegalArgumentException("Expected 1 to 5000 valid catalog courses with department and credit data");
        }

        var request = new Request(batch.term(), batch.source(), chosen);
        String hash = CurriculumImport.sha256(JSON.writeValueAsBytes(request));
        Path output = data.resolve("reports/dhu").resolve(batch.id()).resolve("catalog-batch-" + hash + ".json");
        CurriculumImport.writeAtomically(output, temporary -> JSON.writerWithDefaultPrettyPrinter()
                .writeValue(temporary.toFile(), request));
        System.out.printf("%s | courses=%d | excludedAcceptedRows=%d | sourceReviewItems=%d%n",
                output, chosen.size(), available.size() - chosen.size(), batch.reviewItems());
    }

    private static List<HtmlOfferingParser.Course> reviewedCourses(TreeMap<String, HtmlOfferingParser.Course> available,
                                                                  Path codesFile) throws IOException {
        List<String> codes = JSON.readValue(codesFile.toFile(), new TypeReference<>() {});
        if (codes == null || codes.isEmpty() || new HashSet<>(codes).size() != codes.size()
                || codes.stream().anyMatch(code -> code == null || !available.containsKey(code))) {
            throw new IllegalArgumentException("Reviewed codes must be distinct, exact codes present in the preview");
        }
        return codes.stream().sorted().map(available::get).toList();
    }

    private static Batch html(Path report, Path data, String rawFileId) throws IOException {
        var preview = OfferingImportCommand.readPreview(report);
        return new Batch(preview.batchId(), preview.term(), ImportReportSource.html(preview, data, rawFileId),
                preview.result().catalog(), preview.result().reviewItems().size());
    }

    private static Batch csv(Path report, Path data) throws IOException {
        var document = JSON.readTree(report.toFile());
        var rows = document.path("records");
        int reviews = document.path("reviewItems").asInt(-1);
        if (!"catalog".equals(document.path("dataset").asText()) || !rows.isArray()
                || rows.size() != document.path("acceptedRows").asInt(-1) || reviews < 0
                || !document.path("source").isObject()) {
            throw new IllegalArgumentException("Expected a catalog CSV preview");
        }
        var source = JSON.treeToValue(document.path("source"), CurriculumImport.Provenance.class);
        ImportReportSource.verifyRaw(data, source);
        List<HtmlOfferingParser.Course> courses = new ArrayList<>();
        for (var row : rows) {
            courses.add(JSON.treeToValue(row, HtmlOfferingParser.Course.class));
        }
        return new Batch(document.path("batchId").asText(), document.path("effectiveTerm").asText(), source, courses, reviews);
    }

    private record Batch(String id, String term, CurriculumImport.Provenance source,
                         List<HtmlOfferingParser.Course> courses, int reviewItems) {
    }

    private record Request(String termCode, CurriculumImport.Provenance source, List<HtmlOfferingParser.Course> courses) {
    }
}

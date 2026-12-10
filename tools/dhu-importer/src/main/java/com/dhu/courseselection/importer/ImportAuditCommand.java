package com.dhu.courseselection.importer;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static com.dhu.courseselection.importer.CurriculumImportCommand.require;

final class ImportAuditCommand {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> OPTIONS = Set.of("--manifest", "--data-dir", "--api-base-url");

    private ImportAuditCommand() {
    }

    static void run(String[] args) throws IOException {
        run(args, System.getenv("DHU_IMPORT_API_TOKEN"));
    }

    static void run(String[] args, String apiToken) throws IOException {
        var options = CurriculumImportCommand.parse(args, OPTIONS);
        Path manifestFile = Path.of(require(options, "--manifest")).toAbsolutePath();
        Path data = Path.of(options.getOrDefault("--data-dir", "data")).toAbsolutePath();
        byte[] input = Files.readAllBytes(manifestFile);
        var manifest = JSON.readValue(input, Manifest.class);
        if (manifest == null || manifest.targets() == null || manifest.targets().isEmpty()) {
            throw new IllegalArgumentException("Expected a manifest with at least one target");
        }
        boolean needsApi = manifest.targets().stream().anyMatch(target -> target != null && target.readback() != null);
        var api = needsApi ? new ImportReadback(require(options, "--api-base-url"), apiToken) : null;
        var results = new ArrayList<TargetResult>();
        var scopes = new HashSet<Scope>();
        for (Target target : manifest.targets()) {
            Scope scope = scope(target);
            if (!scopes.add(scope)) {
                throw new IllegalArgumentException("The manifest contains a duplicate target scope");
            }
            results.add(check(target, scope, manifestFile.getParent(), data, api));
        }
        String status = results.stream().anyMatch(row -> "REVIEW_REQUIRED".equals(row.status())) ? "REVIEW_REQUIRED"
                : results.stream().anyMatch(row -> "READY_FOR_IMPORT".equals(row.status()))
                        ? "READY_FOR_IMPORT" : results.stream().allMatch(row -> "READBACK_MATCH".equals(row.status()))
                                ? "READBACK_MATCH" : "COUNTS_MATCH";
        var report = new AuditResult(status, results);
        byte[] output = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(report);
        String hash = CurriculumImport.sha256(output);
        Path outputPath = data.resolve("reports/dhu").resolve("import-audit-" + hash + ".json");
        CurriculumImport.writeAtomically(outputPath, temporary -> Files.write(temporary, output));
        System.out.printf("%s | status=%s | targets=%d%n", outputPath, status, results.size());
    }

    private static Scope scope(Target target) {
        if (target == null || target.dataset() == null || target.expectedRows() == null || target.expectedRows() < 0
                || target.importedRows() != null && target.importedRows() < 0 || target.reports() == null) {
            throw new IllegalArgumentException("Expected dataset, nonnegative row counts and a list of reports");
        }
        return switch (target.dataset()) {
            case "curriculum" -> {
                if (target.expectedRows() == 0 || target.gradeYear() == null
                        || target.gradeYear() < 1900 || target.gradeYear() > 9999
                        || blank(target.major()) || blank(target.planVersion()) || target.term() != null
                        || target.scope() != null) {
                    throw new IllegalArgumentException("Curriculum targets require gradeYear, major and planVersion");
                }
                yield new Scope(target.dataset(), target.gradeYear(), target.major(), target.planVersion(), null, null);
            }
            case "catalog", "classes" -> {
                if (target.term() == null || !target.term().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,39}")
                        || target.scope() == null || !target.scope().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
                        || target.gradeYear() != null || target.major() != null || target.planVersion() != null) {
                    throw new IllegalArgumentException("Offering targets require term and scope");
                }
                yield new Scope(target.dataset(), null, null, null, target.term().toUpperCase(Locale.ROOT),
                        target.scope().toLowerCase(Locale.ROOT));
            }
            default -> throw new IllegalArgumentException("Dataset must be curriculum, catalog or classes");
        };
    }

    private static TargetResult check(Target target, Scope scope, Path manifestDirectory, Path data, ImportReadback api)
            throws IOException {
        if (target.readback() != null && target.importedRows() != null) {
            throw new IllegalArgumentException("Use either readback or importedRows for a target");
        }
        var batches = new TreeMap<String, Batch>();
        for (String name : target.reports()) {
            if (blank(name)) {
                throw new IllegalArgumentException("Report paths cannot be blank");
            }
            var batch = readBatch(manifestDirectory.resolve(name), scope, data);
            var previous = batches.putIfAbsent(batch.id(), batch);
            if (previous != null && !previous.equals(batch)) {
                throw new IllegalArgumentException("Different reports share a batch ID");
            }
        }
        var rows = batches.values().stream().flatMap(batch -> batch.rows().stream()).toList();
        var duplicates = new TreeSet<String>();
        var selections = classSelections(rows);
        var distinct = distinctKeys(rows, selections, duplicates);
        var missing = new TreeSet<String>();
        var unexpected = new TreeSet<String>();
        if (target.expectedKeys() != null) {
            var expected = new HashSet<>(target.expectedKeys());
            if (expected.size() != target.expectedRows() || expected.size() != target.expectedKeys().size()
                    || expected.stream().anyMatch(ImportAuditCommand::blank)) {
                throw new IllegalArgumentException("Expected keys must be nonblank, distinct and match expectedRows");
            }
            if (target.readback() != null) {
                expected = new HashSet<>(expected.stream().map(key -> resolveKey(key, selections)).toList());
            }
            missing.addAll(expected);
            missing.removeAll(distinct);
            unexpected.addAll(distinct);
            unexpected.removeAll(expected);
        }
        var reviewBatches = new TreeMap<String, List<ReviewLine>>();
        batches.values().stream().filter(batch -> !batch.reviewItems().isEmpty())
                .forEach(batch -> reviewBatches.put(batch.id(), batch.reviewItems()));
        var problems = new ArrayList<String>();
        if (batches.isEmpty()) problems.add("NO_BATCH");
        if (distinct.size() != target.expectedRows()) problems.add("STAGED_COUNT_MISMATCH");
        if (!missing.isEmpty() || !unexpected.isEmpty()) problems.add("STAGED_KEY_MISMATCH");
        if (!duplicates.isEmpty()) problems.add("DUPLICATE_KEYS");
        if (!reviewBatches.isEmpty()) problems.add("PENDING_REVIEW");
        var readback = target.readback() == null ? null : compareReadback(
                target, rows, api.read(scope, target.readback()), problems);
        Integer importedRows = readback == null ? target.importedRows() : Integer.valueOf(readback.rows());
        if (importedRows != null && importedRows.intValue() != target.expectedRows()) {
            problems.add("IMPORTED_COUNT_MISMATCH");
        }
        String status = !problems.isEmpty() ? "REVIEW_REQUIRED"
                : readback != null ? "READBACK_MATCH" : importedRows == null ? "READY_FOR_IMPORT" : "COUNTS_MATCH";
        return new TargetResult(scope, status, target.expectedRows(), rows.size(), distinct.size(), importedRows,
                List.copyOf(batches.keySet()), List.copyOf(duplicates), List.copyOf(missing),
                List.copyOf(unexpected), reviewBatches, problems, readback);
    }

    private static ReadbackResult compareReadback(Target target, List<Row> staged, ImportReadback.Records saved,
                                                  List<String> problems) {
        var combined = new ArrayList<>(staged);
        combined.addAll(saved.rows());
        var selections = classSelections(combined);
        var duplicates = new TreeSet<String>();
        var imported = distinctKeys(saved.rows(), selections, duplicates);
        Set<String> expected = target.expectedKeys() == null ? distinctKeys(staged, selections, new TreeSet<>())
                : new HashSet<>(target.expectedKeys().stream().map(key -> resolveKey(key, selections)).toList());
        var missing = new TreeSet<>(expected);
        missing.removeAll(imported);
        var unexpected = new TreeSet<>(imported);
        unexpected.removeAll(expected);
        if (!missing.isEmpty() || !unexpected.isEmpty()) problems.add("IMPORTED_KEY_MISMATCH");
        if (!duplicates.isEmpty()) problems.add("IMPORTED_DUPLICATE_KEYS");
        return new ReadbackResult(saved.ids(), saved.rows().size(), imported.size(),
                List.copyOf(missing), List.copyOf(unexpected), List.copyOf(duplicates));
    }

    private static Batch readBatch(Path file, Scope scope, Path data) throws IOException {
        if (file.getFileName().toString().equals("offering-preview.json")) {
            var preview = OfferingImportCommand.readPreview(file);
            if (!preview.term().equals(scope.term()) || !preview.scope().equals(scope.scope())) {
                throw new IllegalArgumentException("HTML batch term or scope does not match the target");
            }
            var result = preview.result();
            List<Row> rows = switch (scope.dataset()) {
                case "catalog" -> result.catalog().stream().map(course -> courseRow(course.courseCode())).toList();
                case "classes" -> result.classes().stream().map(ImportAuditCommand::classRow).toList();
                default -> throw new IllegalArgumentException("Expected a curriculum report for the curriculum target");
            };
            var dataset = HtmlOfferingParser.Dataset.valueOf(scope.dataset().toUpperCase(Locale.ROOT));
            if (!result.observedTables().contains(dataset) && rows.isEmpty()) {
                throw new IllegalArgumentException("Expected a table for the specified dataset in the HTML report");
            }
            return new Batch(preview.batchId(), rows, result.reviewItems().stream().map(review ->
                    new ReviewLine(review.reason(), null, review.sourceLocation().table(),
                            review.sourceLocation().row())).toList());
        }

        var report = JSON.readTree(file.toFile());
        String batchId = report.path("batchId").asText();
        int reviews = report.path("reviewItems").asInt(-1);
        if (!batchId.matches("[0-9a-f]{64}") || reviews < 0 || !report.path("source").isObject()) {
            throw new IllegalArgumentException("Expected an importer report with source, batch ID and review count");
        }
        var reviewItems = reviewLines(file, report, reviews);
        if (scope.dataset().equals("curriculum")) {
            var rows = CurriculumDraftCommand.readRecords(file, data, report, batchId).stream()
                    .filter(row -> row.path("gradeYear").asInt(-1) == scope.gradeYear()
                            && row.path("major").asText().equals(scope.major())
                            && row.path("planVersion").asText().equals(scope.planVersion()))
                    .map(row -> courseRow(row.path("courseCode").asText())).toList();
            return new Batch(batchId, rows, reviewItems);
        }
        JsonNode records = report.path("records");
        if (!file.getFileName().toString().equals("csv-preview.json")
                || !scope.dataset().equals(report.path("dataset").asText())
                || !scope.term().equals(report.path("effectiveTerm").asText()) || !records.isArray()
                || records.size() != report.path("acceptedRows").asInt(-1)) {
            throw new IllegalArgumentException("CSV dataset, term or record count does not match the target");
        }
        var rows = new ArrayList<Row>();
        for (JsonNode row : records) {
            rows.add(scope.dataset().equals("catalog") ? courseRow(row.path("courseCode").asText())
                    : classRow(JSON.treeToValue(row, HtmlOfferingParser.TeachingClass.class)));
        }
        return new Batch(batchId, rows, reviewItems);
    }

    private static List<ReviewLine> reviewLines(Path file, JsonNode report, int count) throws IOException {
        if (count == 0) {
            return List.of();
        }
        JsonNode lines = file.getFileName().toString().equals("import-summary.json")
                ? JSON.readTree(file.resolveSibling("rejected-records.json").toFile())
                : report.path("rejectedRecords");
        if (!lines.isArray() || lines.size() != count) {
            throw new IllegalArgumentException("Review line count does not match the report");
        }
        var result = new ArrayList<ReviewLine>();
        for (var item : lines) {
            var location = item.path("sourceLocation");
            result.add(new ReviewLine(item.path("reason").asText(), position(location.path("page")),
                    position(location.path("table")), position(item.has("line") ? item.path("line") : location.path("row"))));
        }
        return List.copyOf(result);
    }

    private static Integer position(JsonNode node) {
        return node.isIntegralNumber() ? node.asInt() : null;
    }

    static Row courseRow(String code) {
        if (!CurriculumRows.courseCode(code)) {
            throw new IllegalArgumentException("Report contains an invalid course code");
        }
        return new Row(code, "");
    }

    private static Row classRow(HtmlOfferingParser.TeachingClass row) {
        return classRow(row.courseCode(), row.selectionNo(), row.classNo(), row.department());
    }

    static Row classRow(String courseCode, String selectionNo, String classNo, String department) {
        courseRow(courseCode);
        String selection = blank(selectionNo) ? "" : "selection/" + selectionNo;
        String classNumber = blank(classNo) ? "" : "class/" + courseCode + "/" + classNo + "/" + department;
        if (selection.isEmpty() && classNumber.isEmpty()) {
            throw new IllegalArgumentException("Teaching class has no selection number or class number");
        }
        return new Row(selection, classNumber);
    }

    private static Map<String, Set<String>> classSelections(List<Row> rows) {
        Map<String, Set<String>> selectionsByClass = new HashMap<>();
        for (var row : rows) {
            if (!row.key().isEmpty() && !row.classNumber().isEmpty()) {
                selectionsByClass.computeIfAbsent(row.classNumber(), ignored -> new TreeSet<>()).add(row.key());
            }
        }
        return selectionsByClass;
    }

    private static String resolveKey(String key, Map<String, Set<String>> selections) {
        var matches = selections.getOrDefault(key, Set.of());
        return matches.size() == 1 ? matches.iterator().next() : key;
    }

    private static Set<String> distinctKeys(List<Row> rows, Map<String, Set<String>> selections, Set<String> duplicates) {
        classSelections(rows).forEach((classNumber, choices) -> {
            if (choices.size() > 1) duplicates.add(classNumber);
        });
        var distinct = new HashSet<String>();
        for (var row : rows) {
            String key = row.key().isEmpty()
                    ? resolveKey(row.classNumber(), selections) : row.key();
            if (!distinct.add(key)) duplicates.add(key);
        }
        return distinct;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private record Manifest(List<Target> targets) {
    }

    private record Target(String dataset, Integer gradeYear, String major, String planVersion, String term,
                          String scope, Integer expectedRows, Integer importedRows, List<String> reports,
                          List<String> expectedKeys, ImportReadback.Target readback) {
    }

    record Scope(String dataset, Integer gradeYear, String major, String planVersion, String term, String scope) {
    }

    record Row(String key, String classNumber) {
    }

    private record Batch(String id, List<Row> rows, List<ReviewLine> reviewItems) {
    }

    private record ReviewLine(String reason, Integer page, Integer table, Integer row) {
    }

    private record TargetResult(Scope scope, String status, int expectedRows, int stagedRows, int uniqueRows,
                                Integer importedRows, List<String> batchIds, List<String> duplicateKeys,
                                List<String> missingKeys, List<String> unexpectedKeys,
                                Map<String, List<ReviewLine>> reviewBatches, List<String> problems,
                                @JsonInclude(JsonInclude.Include.NON_NULL) ReadbackResult readback) {
    }

    private record ReadbackResult(List<Long> ids, int rows, int uniqueRows, List<String> missingKeys,
                                  List<String> unexpectedKeys, List<String> duplicateKeys) {
    }

    private record AuditResult(String status, List<TargetResult> targets) {
    }
}

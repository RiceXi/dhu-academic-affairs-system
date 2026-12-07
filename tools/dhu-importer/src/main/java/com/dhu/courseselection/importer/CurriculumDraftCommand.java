package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;

import static com.dhu.courseselection.importer.CurriculumImportCommand.require;
import static com.dhu.courseselection.importer.CurriculumRows.clean;

final class CurriculumDraftCommand {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final Set<String> OPTIONS = Set.of(
            "--report", "--grade-year", "--major", "--major-code", "--plan-version", "--data-dir"
    );
    private static final List<String> COURSE_FIELDS = List.of(
            "courseCode", "courseName", "credits", "suggestedTerm", "category", "courseNature", "hours", "sourceLocation"
    );

    private CurriculumDraftCommand() {
    }

    static void run(String[] args) throws IOException {
        var options = CurriculumImportCommand.parse(args, OPTIONS);
        Path path = Path.of(require(options, "--report"));
        Path data = Path.of(options.getOrDefault("--data-dir", "data")).toAbsolutePath();
        String year = require(options, "--grade-year");
        String majorName = clean(require(options, "--major"));
        String majorCode = require(options, "--major-code").toUpperCase(Locale.ROOT);
        String version = require(options, "--plan-version");
        if (!year.matches("(19|[2-9][0-9])[0-9]{2}") || !majorCode.matches("[A-Z0-9][A-Z0-9._-]{0,39}")
                || !version.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("Expected a four-digit grade year, T05 major code and stable plan version");
        }
        var report = JSON.readTree(path.toFile());
        String batchId = report.path("batchId").asText();
        JsonNode source = report.path("source");
        if (!batchId.matches("[0-9a-f]{64}") || !source.isObject() || !report.path("status").asText().equals("STAGED")
                || report.path("reviewItems").asInt(-1) != 0) {
            throw new IllegalArgumentException("Expected a staged curriculum report with no pending review items");
        }
        List<JsonNode> records = readRecords(path, data, report, batchId);
        int gradeYear = Integer.parseInt(year);
        var selected = new TreeMap<String, JsonNode>();
        for (JsonNode row : records) {
            if (row.path("gradeYear").asInt(-1) == gradeYear && row.path("major").asText().equals(majorName)
                    && row.path("planVersion").asText().equals(version)) {
                String code = row.path("courseCode").asText();
                if (!CurriculumRows.courseCode(code) || selected.putIfAbsent(code, row) != null) {
                    throw new IllegalArgumentException("Selected plan contains invalid or duplicate course codes");
                }
            }
        }
        if (selected.isEmpty() || selected.size() > 2000) {
            throw new IllegalArgumentException("Expected 1 to 2000 courses for the selected year, major and version");
        }

        var request = JSON.createObjectNode().put("gradeYear", gradeYear).put("majorCode", majorCode)
                .put("planVersion", version.toUpperCase(Locale.ROOT));
        request.set("source", source);
        var courses = request.putArray("courses");
        for (JsonNode row : selected.values()) {
            var course = courses.addObject();
            for (String field : COURSE_FIELDS) {
                if (row.has(field)) course.set(field, row.get(field));
            }
        }
        String hash = CurriculumImport.sha256(JSON.writeValueAsBytes(request));
        Path target = data.resolve("reports/dhu").resolve(batchId).resolve("curriculum-draft-" + hash + ".json");
        CurriculumImport.writeAtomically(target, temporary -> JSON.writerWithDefaultPrettyPrinter()
                .writeValue(temporary.toFile(), request));
        System.out.printf("%s | courses=%d%n", target, selected.size());
    }

    private static List<JsonNode> readRecords(Path report, Path data, JsonNode document, String batchId) throws IOException {
        List<JsonNode> rows = new ArrayList<>();
        switch (report.getFileName().toString()) {
            case "csv-preview.json" -> {
                if (!document.path("dataset").asText().equals("curriculum") || !document.path("records").isArray()) {
                    throw new IllegalArgumentException("Expected a curriculum CSV preview");
                }
                document.path("records").forEach(rows::add);
            }
            case "import-summary.json" -> {
                Path staged = data.resolve("normalized/dhu").resolve(batchId).resolve("curriculum-courses.jsonl");
                try (var input = Files.newBufferedReader(staged)) {
                    String line;
                    while ((line = input.readLine()) != null) {
                        JsonNode row = JSON.readTree(line);
                        if (!row.path("source").equals(document.path("source"))) {
                            throw new IllegalArgumentException("Staged row source does not match the curriculum report");
                        }
                        rows.add(row);
                    }
                }
            }
            default -> throw new IllegalArgumentException("Expected csv-preview.json or import-summary.json");
        }
        if (rows.size() != document.path("acceptedRows").asInt(-1)) {
            throw new IllegalArgumentException("Staged row count does not match the curriculum report");
        }
        return rows;
    }
}

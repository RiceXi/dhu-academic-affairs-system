package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImportReconciliationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TERM = "20262027A";
    private static final String TIME = "2026-12-02T06:22:00Z";
    private static final String CSV_CATALOG = "courseCode,courseName,credits,department\n";
    private static final String CSV_CLASSES = "courseCode,courseName,selectionNo,classNo,capacity,department,weeks,dayOfWeek,periods,room\n";
    private static final String HTML_CATALOG = """
            <table><tr><th>课程名称</th><th>课程代码</th><th>学分</th><th>开课学院</th></tr>
            <tr><td>演示课程</td><td>010011</td><td>3</td><td>演示学院</td></tr>
            <tr><td>待复核课程</td><td>010012</td><td>2</td><td></td></tr></table>
            """;

    @TempDir
    Path data;

    @Test
    void buildsCatalogRequestFromHtmlOnlyAfterExplicitReviewAndChecksRawHash() throws Exception {
        Path raw = data.resolve("raw/dhu/catalog.html");
        Files.createDirectories(raw.getParent());
        Files.writeString(raw, HTML_CATALOG);
        run("offerings", "--file", raw.toString(), "--term", TERM, "--scope", "whole-term");
        Path preview = only("offering-preview\\.json");
        assertThrows(IllegalArgumentException.class, () -> run("catalog-batch", "--report", preview.toString(),
                "--raw-file-id", "dhu/catalog.html"));
        Path codes = Files.writeString(data.resolve("approved.json"), "[\"010011\"]");
        run("catalog-batch", "--report", preview.toString(), "--raw-file-id", "dhu/catalog.html",
                "--reviewed-codes", codes.toString());
        var request = read(only("catalog-batch-.*\\.json"));
        assertEquals(TERM, request.path("termCode").asText());
        assertEquals(read(preview).path("contentHash"), request.at("/source/contentHash"));
        assertEquals(1, request.path("courses").size());
        assertEquals("010011", request.at("/courses/0/courseCode").asText());
        assertEquals(2, request.at("/courses/0/sourceLocation/row").asInt());
        Files.writeString(raw, HTML_CATALOG + "<p>改变原始文件</p>");
        assertThrows(IllegalArgumentException.class, () -> run("catalog-batch", "--report", preview.toString(),
                "--raw-file-id", "dhu/catalog.html", "--reviewed-codes", codes.toString()));
    }

    @Test
    void buildsCatalogRequestFromCsvAndValidatesReviewedCodes() throws Exception {
        Path preview = csv("catalog.csv", "catalog", CSV_CATALOG + "010011,演示课程,3,演示学院\n");
        run("catalog-batch", "--report", preview.toString());
        run("catalog-batch", "--report", preview.toString());
        var request = read(only("catalog-batch-.*\\.json"));
        assertEquals(read(preview).path("source"), request.path("source"));
        assertEquals("演示学院", request.at("/courses/0/department").asText());
        Files.writeString(data.resolve("unknown.json"), "[\"010012\"]");
        assertThrows(IllegalArgumentException.class, () -> run("catalog-batch", "--report", preview.toString(),
                "--reviewed-codes", data.resolve("unknown.json").toString()));
    }

    @Test
    void reconcilesSeveralReportsAndShowsMissingPlansDuplicatesAndImportedCountDifferences() throws Exception {
        Path catalog = csv("catalog.csv", "catalog", CSV_CATALOG + "010011,演示课程,3,演示学院\n");
        Path first = csv("classes-one.csv", "classes",
                CSV_CLASSES + "010011,演示课程,000031,01,30,演示学院,,,,\n");
        Path second = csv("classes-two.csv", "classes",
                CSV_CLASSES + "010011,演示课程,,01,30,演示学院,,,,\n010012,待复核课程,000032,02,异常,演示学院,,,,\n");
        Path plan = csv("plan.csv", "curriculum", """
                gradeYear,major,planVersion,courseCode,courseName,credits,suggestedTerm
                2026,演示专业,v1,010011,演示课程,3,1A
                """);
        var manifest = JSON.createObjectNode();
        var targets = manifest.putArray("targets");
        offering(targets, "catalog", 1, catalog, catalog).put("importedRows", 0)
                .putArray("expectedKeys").add("010012");
        offering(targets, "classes", 1, first, second);
        targets.addObject().put("dataset", "curriculum").put("gradeYear", 2026)
                .put("major", "其他专业").put("planVersion", "v1").put("expectedRows", 1)
                .putArray("reports").add(relative(plan));
        Path manifestFile = data.resolve("manifest.json");
        JSON.writeValue(manifestFile.toFile(), manifest);
        run("import-audit", "--manifest", manifestFile.toString());
        run("import-audit", "--manifest", manifestFile.toString());

        var audit = read(only("import-audit-.*\\.json"));
        assertEquals("REVIEW_REQUIRED", audit.path("status").asText());
        assertEquals(1, audit.at("/targets/0/stagedRows").asInt());
        assertEquals("STAGED_KEY_MISMATCH", audit.at("/targets/0/problems/0").asText());
        assertEquals("IMPORTED_COUNT_MISMATCH", audit.at("/targets/0/problems/1").asText());
        assertEquals("010012", audit.at("/targets/0/missingKeys/0").asText());
        assertEquals("010011", audit.at("/targets/0/unexpectedKeys/0").asText());
        assertEquals(2, audit.at("/targets/1/stagedRows").asInt());
        assertEquals(1, audit.at("/targets/1/uniqueRows").asInt());
        assertEquals("selection/000031", audit.at("/targets/1/duplicateKeys/0").asText());
        var reviews = audit.at("/targets/1/reviewBatches");
        assertEquals(1, reviews.size());
        assertEquals(3, reviews.elements().next().get(0).path("row").asInt());
        assertEquals("STAGED_COUNT_MISMATCH", audit.at("/targets/2/problems/0").asText());
    }

    @Test
    void requiresImportedCountsForFinalMatchingAndRejectsWrongHtmlScopes() throws Exception {
        Path file = Files.writeString(data.resolve("offerings.html"),
                HTML_CATALOG.replace("<tr><td>待复核课程</td><td>010012</td><td>2</td><td></td></tr>", ""));
        run("offerings", "--file", file.toString(), "--term", TERM, "--scope", "whole-term");
        Path preview = only("offering-preview\\.json");
        var manifest = JSON.createObjectNode();
        var target = offering(manifest.putArray("targets"), "catalog", 1, preview).put("scope", "another-scope");
        Path input = data.resolve("manifest.json");
        JSON.writeValue(input.toFile(), manifest);
        assertThrows(IllegalArgumentException.class, () -> run("import-audit", "--manifest", input.toString()));
        target.put("scope", "whole-term");
        JSON.writeValue(input.toFile(), manifest);
        run("import-audit", "--manifest", input.toString());
        assertEquals("READY_FOR_IMPORT", read(only("import-audit-.*\\.json")).path("status").asText());
        target.put("importedRows", 1);
        JSON.writeValue(input.toFile(), manifest);
        run("import-audit", "--manifest", input.toString());
        try (var reports = Files.list(data.resolve("reports/dhu"))) {
            var matches = new ArrayList<String>();
            for (Path path : reports.filter(p -> p.getFileName().toString().startsWith("import-audit-")).toList()) {
                matches.add(read(path).path("status").asText());
            }
            assertTrue(matches.containsAll(List.of("READY_FOR_IMPORT", "COUNTS_MATCH")));
        }
    }

    @Test
    void comparesEveryCatalogPageEvenWhenTheImportedCountMatches() throws Exception {
        var rows = new StringBuilder(CSV_CATALOG);
        var codes = new ArrayList<String>();
        for (int index = 1; index <= 101; index++) {
            String code = String.format(Locale.ROOT, "%06d", index);
            codes.add(code);
            rows.append(code).append(",演示课程,3,演示学院\n");
        }
        var manifest = JSON.createObjectNode();
        var target = offering(manifest.putArray("targets"), "catalog", codes.size(),
                csv("catalog.csv", "catalog", rows.toString()));
        target.putObject("readback").putArray("batchIds").add(7);
        Path input = data.resolve("manifest.json");
        JSON.writeValue(input.toFile(), manifest);

        var lastCode = new AtomicReference<>(codes.getLast());
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/admin/academic/catalog/batches/7", exchange -> {
            try (exchange) {
                if (!"GET".equals(exchange.getRequestMethod())
                        || !"Bearer synthetic-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
                boolean second = "page=2&size=100".equals(exchange.getRequestURI().getQuery());
                var response = JSON.createObjectNode().put("code", "OK");
                var page = response.putObject("data").put("batchId", 7).put("termCode", TERM).putObject("courses")
                        .put("page", second ? 2 : 1).put("size", 100).put("total", 101);
                var items = page.putArray("items");
                (second ? List.of(lastCode.get()) : codes.subList(0, 100))
                        .forEach(code -> items.addObject().put("courseCode", code));
                byte[] body = JSON.writeValueAsBytes(response);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        String[] args = {"--manifest", input.toString(), "--data-dir", data.toString(), "--api-base-url", url};
        try {
            ImportAuditCommand.run(args, "synthetic-token");
            var matched = read(only("import-audit-.*\\.json"));
            assertEquals("READBACK_MATCH", matched.path("status").asText());
            assertEquals(101, matched.at("/targets/0/readback/uniqueRows").asInt());

            lastCode.set("999999");
            ImportAuditCommand.run(args, "synthetic-token");
            var mismatch = auditWithStatus("REVIEW_REQUIRED");
            assertEquals(101, mismatch.at("/targets/0/importedRows").asInt());
            assertEquals("000101", mismatch.at("/targets/0/readback/missingKeys/0").asText());
            assertEquals("999999", mismatch.at("/targets/0/readback/unexpectedKeys/0").asText());

            lastCode.set("000001");
            ImportAuditCommand.run(args, "synthetic-token");
            var duplicate = auditWithStatus("REVIEW_REQUIRED", "000001");
            assertEquals(100, duplicate.at("/targets/0/readback/uniqueRows").asInt());
        } finally {
            server.stop(0);
        }
    }

    private JsonNode auditWithStatus(String status, String... duplicateKeys) throws Exception {
        try (var reports = Files.list(data.resolve("reports/dhu"))) {
            for (Path path : reports.filter(p -> p.getFileName().toString().startsWith("import-audit-")).toList()) {
                var result = read(path);
                var keys = result.at("/targets/0/readback/duplicateKeys");
                if (status.equals(result.path("status").asText()) && keys.size() == duplicateKeys.length
                        && (duplicateKeys.length == 0 || duplicateKeys[0].equals(keys.get(0).asText()))) {
                    return result;
                }
            }
        }
        throw new AssertionError("No readback report with status " + status);
    }

    private ObjectNode offering(ArrayNode targets, String dataset, int expected, Path... reports) {
        var target = targets.addObject().put("dataset", dataset).put("term", TERM)
                .put("scope", "whole-term").put("expectedRows", expected);
        var sources = target.putArray("reports");
        for (Path report : reports) sources.add(relative(report));
        return target;
    }

    private Path csv(String name, String dataset, String text) throws Exception {
        var file = Files.writeString(data.resolve(name), text);
        String hash = CurriculumImport.sha256(Files.readAllBytes(file));
        if ("curriculum".equals(dataset)) {
            run("csv", "--file", file.toString(), "--dataset", dataset);
        } else {
            run("csv", "--file", file.toString(), "--dataset", dataset, "--term", TERM);
        }
        try (var paths = Files.walk(data.resolve("reports"))) {
            for (var report : paths.filter(p -> p.getFileName().toString().equals("csv-preview.json")).toList()) {
                if (read(report).at("/source/contentHash").asText().equals(hash)) return report;
            }
        }
        throw new AssertionError("Expected a CSV preview");
    }

    private String relative(Path file) {
        return data.relativize(file).toString();
    }

    private void run(String... args) throws Exception {
        var options = new ArrayList<>(List.of(args));
        options.addAll(List.of("--data-dir", data.toString()));
        if (args[0].equals("csv") || args[0].equals("offerings")) {
            options.addAll(List.of("--fetched-at", TIME));
        }
        CurriculumImportCommand.main(options.toArray(String[]::new));
    }

    private Path only(String pattern) throws Exception {
        try (var paths = Files.walk(data.resolve("reports"))) {
            var reports = paths.filter(path -> path.getFileName().toString().matches(pattern)).toList();
            assertEquals(1, reports.size());
            return reports.getFirst();
        }
    }

    private JsonNode read(Path path) throws Exception {
        return JSON.readTree(path.toFile());
    }
}

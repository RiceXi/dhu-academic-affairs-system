package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OfferingSnapshotDiffTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path data;

    @Test
    void reportsCourseAndClassChangesBetweenCompleteSnapshots() throws Exception {
        String original = catalog(course("010001", "2"), course("010002", "2"), course("010003", "3.0"))
                + classes(section("000031", "010001", "100"), section("000032", "010002", "100"));
        String latest = catalog(course("010003", "3"), course("010002", "3"), course("010004", "4"))
                + classes(section("000032", "010002", "120"), section("000034", "010004", "100"));
        Path baseline = run("01", original, "term", "both", null);
        byte[] baselineBytes = Files.readAllBytes(baseline);
        Path current = run("02", latest, "term", "both", baseline);

        var report = difference(baseline, current);
        assertEquals("20262027A", report.path("term").asText());
        assertEquals("term", report.path("scope").asText());
        assertEquals("010004", report.at("/catalog/added/0/courseCode").asText());
        assertEquals("010001", report.at("/catalog/removed/0/courseCode").asText());
        assertEquals(2, report.at("/catalog/modified/0/before/credits").asInt());
        assertEquals(3, report.at("/catalog/modified/0/after/credits").asInt());
        assertEquals(1, report.at("/catalog/unchanged").asInt());
        assertEquals("000034", report.at("/classes/added/0/selectionNo").asText());
        assertEquals("000031", report.at("/classes/removed/0/selectionNo").asText());
        assertEquals("selection/000032", report.at("/classes/modified/0/identity").asText());
        assertEquals(100, report.at("/classes/modified/0/before/counts/capacity").asInt());
        assertEquals(120, report.at("/classes/modified/0/after/counts/capacity").asInt());
        assertTrue(report.at("/classes/deletionGuards").isEmpty());
        assertArrayEquals(baselineBytes, Files.readAllBytes(baseline));
    }

    @Test
    void requiresCoverageAndRecognizedTablesForEachDataset() throws Exception {
        Path baseline = run("01", catalog(course("010001", "2")) + classes(section("000031", "010001", "100")),
                "term", "both", null);

        Path partial = run("02", catalog() + classes(), "term", "catalog", baseline);
        var partialDiff = difference(baseline, partial);
        assertEquals("010001", partialDiff.at("/catalog/removed/0/courseCode").asText());
        assertTrue(partialDiff.at("/classes/removed").isEmpty());
        assertEquals(1, partialDiff.at("/classes/unconfirmedMissing").asInt());
        assertEquals("CURRENT_NOT_DECLARED_COMPLETE", partialDiff.at("/classes/deletionGuards/0").asText());

        Path invalid = run("03", catalog(course("010001", "invalid"))
                + classes().replace("<th>上课地点</th>", ""), "term", "both", baseline);
        var invalidDiff = difference(baseline, invalid);
        assertTrue(invalidDiff.at("/catalog/removed").isEmpty());
        assertEquals(1, invalidDiff.at("/catalog/unconfirmedMissing").asInt());
        assertEquals("CURRENT_HAS_REVIEW_ITEMS", invalidDiff.at("/catalog/deletionGuards/0").asText());
        assertTrue(invalidDiff.at("/classes/removed").isEmpty());
        assertEquals(1, invalidDiff.at("/classes/unconfirmedMissing").asInt());
        assertEquals("CURRENT_TABLE_NOT_RECOGNIZED", invalidDiff.at("/classes/deletionGuards/0").asText());
    }

    @Test
    void keepsUnmatchedClassesPendingWhenExportsUseDifferentIdentifiers() throws Exception {
        String before = classes(section("000031", "010001", "100"));
        String after = before.replace("选课序号", "教学班号").replace("000031", "001");
        Path baseline = run("01", before, "term", "classes", null);
        Path current = run("02", after, "term", "classes", baseline);

        var classes = difference(baseline, current).path("classes");
        assertEquals("001", classes.at("/added/0/classNo").asText());
        assertTrue(classes.path("removed").isEmpty());
        assertEquals(1, classes.path("unconfirmedMissing").asInt());
        assertEquals("NO_COMMON_CLASS_IDENTIFIER", classes.at("/deletionGuards/0").asText());
    }

    @Test
    void acceptsOlderUnscopedReportsWithoutTreatingThemAsComplete() throws Exception {
        Path baseline = run("01", catalog(course("010001", "2")), null, null, null);
        var legacy = JSON.readValue(baseline.toFile(), com.fasterxml.jackson.databind.node.ObjectNode.class);
        legacy.remove(List.of("scope", "completeFor"));
        legacy.put("parserVersion", "t08-1");
        legacy.withObject("/result").remove("observedTables");
        JSON.writeValue(baseline.toFile(), legacy);

        Path current = run("02", catalog(), null, null, baseline);
        var catalog = difference(baseline, current).path("catalog");
        assertTrue(catalog.path("removed").isEmpty());
        assertEquals(1, catalog.path("unconfirmedMissing").asInt());
        assertEquals("SCOPE_UNDECLARED", catalog.at("/deletionGuards/0").asText());
        var error = assertThrows(IllegalArgumentException.class,
                () -> run("03", catalog(), "other-scope", "catalog", baseline));
        assertTrue(error.getMessage().contains("same source, term and scope"));
    }

    @Test
    void comparesARecaptureOfEarlierBytesUsingTheNewCaptureTime() throws Exception {
        String original = catalog(course("010001", "2"));
        Path first = run("01", original, "term", "catalog", null);
        Path second = run("02", catalog(course("010001", "3")), "term", "catalog", first);
        Path third = run("03", original, "term", "catalog", second);

        assertFalse(first.equals(third));
        assertEquals(third, run("03", original, "term", "catalog", second));
        var report = difference(second, third);
        assertEquals("2026-12-02T06:03:00Z", report.path("currentFetchedAt").asText());
        assertEquals(2, report.at("/catalog/modified/0/after/credits").asInt());
    }

    private Path run(String minute, String html, String scope, String coverage, Path previous) throws Exception {
        String time = "2026-12-02T06:" + minute + ":00Z";
        Path input = Files.writeString(data.resolve(minute + ".html"), html);
        List<String> args = new ArrayList<>(List.of("offerings", "--file", input.toString(), "--term", "20262027A",
                "--fetched-at", time, "--data-dir", data.toString()));
        if (scope != null) args.addAll(List.of("--scope", scope));
        if (coverage != null) args.addAll(List.of("--complete", coverage));
        if (previous != null) args.addAll(List.of("--compare-to", previous.toString()));
        CurriculumImportCommand.main(args.toArray(String[]::new));

        try (var paths = Files.walk(data.resolve("reports"))) {
            for (Path path : paths.filter(file -> file.getFileName().toString().equals("offering-preview.json")).toList()) {
                if (time.equals(JSON.readTree(path.toFile()).path("fetchedAt").asText())) return path;
            }
        }
        throw new AssertionError("Missing preview for capture " + time);
    }

    private JsonNode difference(Path baseline, Path current) throws Exception {
        return JSON.readTree(current.resolveSibling("offering-diff-from-" + baseline.getParent().getFileName()
                + ".json").toFile());
    }

    private String catalog(String... rows) {
        return "<table><tr><th>课程代码</th><th>课程名称</th><th>学分</th><th>开课学院</th></tr>"
                + String.join("", rows) + "</table>";
    }

    private String classes(String... rows) {
        return "<table><tr><th>选课序号</th><th>课程编号</th><th>课程名称</th><th>容量</th>"
                + "<th>上课周次</th><th>上课时间</th><th>上课地点</th></tr>"
                + String.join("", rows) + "</table>";
    }

    private String course(String code, String credits) {
        return "<tr><td>%s</td><td>演示课程</td><td>%s</td><td>演示学院</td></tr>".formatted(code, credits);
    }

    private String section(String selectionNo, String code, String capacity) {
        return ("<tr><td>%s</td><td>%s</td><td>演示课程</td><td>%s</td>"
                + "<td>1-16周</td><td>周一.2.3节</td><td>测试101</td></tr>").formatted(selectionNo, code, capacity);
    }
}

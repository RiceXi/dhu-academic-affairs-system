package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManualCsvImportTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CATALOG_HEADER = "courseCode,courseName,credits,department\n";
    private static final String PLAN_HEADER = "年级,专业,方案版本,课程代码,课程名称,学分,建议学期";

    @TempDir
    Path data;

    @Test
    void importsUtf8WithBomQuotedFieldsAndPhysicalLineNumbers() throws Exception {
        String text = "\ufeff" + PLAN_HEADER + "\r\n"
                + "2026级,合成专业,v1,010011,\"演示,课程 \"\"甲\"\"\r\n第二行\",3,1a\r\n"
                + "2026,合成专业,v1,010012,另一门课程,bad,1B\r\n"
                + "2026,合成专业,v1,010011,重复课程,3,1A\r\n";
        Path csv = Files.writeString(data.resolve("plan.csv"), text);
        run(csv, "curriculum", "2026-12-02T06:04:00Z");

        var preview = report();
        assertEquals(1, preview.path("acceptedRows").asInt());
        assertEquals("REVIEW_REQUIRED", preview.path("status").asText());
        assertEquals("演示,课程 \"甲\" 第二行", preview.at("/records/0/courseName").asText());
        assertEquals("010011", preview.at("/records/0/courseCode").asText());
        assertEquals("1A", preview.at("/records/0/suggestedTerm").asText());
        assertEquals(2, preview.at("/records/0/sourceLocation/row").asInt());
        assertEquals(4, preview.at("/rejectedRecords/0/line").asInt());
        assertEquals("credits", preview.at("/rejectedRecords/0/fields/0").asText());
        assertEquals(5, preview.at("/rejectedRecords/1/line").asInt());
        assertEquals("DUPLICATE_PLAN_COURSE", preview.at("/rejectedRecords/1/reason").asText());
    }

    @Test
    void supportsColumnMappingAndReusesTheOriginalBatch() throws Exception {
        Path csv = Files.writeString(data.resolve("catalog.csv"), "编号,名称,学分,开课学院\n010011,演示课程,3,测试学院\n");
        Path mapping = Files.writeString(data.resolve("mapping.json"), """
                {"编号":"courseCode","名称":"courseName"}
                """);
        run(csv, "catalog", "2026-12-02T06:04:00Z", "--term", "20262027A", "--mapping", mapping.toString());

        var preview = report();
        assertEquals("STAGED", preview.path("status").asText());
        assertEquals("010011", preview.at("/records/0/courseCode").asText());
        assertEquals("manual-csv", preview.at("/source/sourceId").asText());
        assertEquals("urn:dhu:manual-csv:" + preview.path("batchId").asText(),
                preview.at("/source/sourceUrl").asText());
        Path raw = data.resolve("raw").resolve(preview.at("/source/rawFileId").asText());
        assertArrayEquals(Files.readAllBytes(csv), Files.readAllBytes(raw));

        Files.writeString(mapping, """
                {"名称":"courseName","编号":"courseCode"}
                """);
        run(csv, "catalog", "2026-12-02T06:06:00Z", "--term", "20262027A", "--mapping", mapping.toString());
        assertEquals(preview, report());
    }

    @Test
    void appliesTeachingClassValidationAndIgnoresTeacherNames() throws Exception {
        Path csv = Files.writeString(data.resolve("classes.csv"), """
                term,courseCode,courseName,selectionNo,capacity,applied,enrolled,weeks,dayOfWeek,periods,room,任课教师
                20262027A,010011,演示课程,000031,80,81,79,1-16周,1,2.3,测试101,合成姓名
                20262027A,010012,演示课程,000032,80,81,81,1-16周,1,2.3,测试101,合成姓名
                20262027B,010013,演示课程,000033,80,81,79,1-16周,1,2.3,测试101,合成姓名
                """);
        run(csv, "classes", "2026-12-02T06:04:00Z", "--term", "20262027a");

        var preview = report();
        assertEquals(1, preview.path("acceptedRows").asInt());
        assertEquals(2, preview.path("reviewItems").asInt());
        assertEquals("000031", preview.at("/records/0/selectionNo").asText());
        assertEquals(3, preview.at("/records/0/schedule/periods/1").asInt());
        assertEquals("capacityCounts", preview.at("/rejectedRecords/0/fields/0").asText());
        assertEquals("term", preview.at("/rejectedRecords/1/fields/0").asText());
        assertFalse(preview.toString().contains("合成姓名"));
    }

    @Test
    void reportsMalformedRowsWithoutMisaligningLaterFields() {
        String csv = CATALOG_HEADER + "010011,演示课程,3,测试学院\n"
                + "010012,列数不足,2\n010013,\"未关闭的引号,3,测试学院\n010014,后续内容,3,测试学院\n";
        var preview = validateCatalog(csv);
        assertEquals(1, preview.records().size());
        assertEquals(List.of(new ManualCsvRows.Review(4, "MALFORMED_CSV", List.of()),
                new ManualCsvRows.Review(3, "COLUMN_COUNT_MISMATCH", List.of())), preview.reviews());
    }

    @Test
    void rejectsAmbiguousHeadersAndInvalidEncoding() {
        var ambiguous = validateCatalog("courseCode,课程代码,courseName,credits,department\n010011,010012,课程,3,学院\n");
        assertTrue(ambiguous.records().isEmpty());
        assertEquals("DUPLICATE_HEADER_FIELD", ambiguous.reviews().getFirst().reason());
        var unknown = ManualCsvRows.validate(CATALOG_HEADER.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                ManualCsvRows.Dataset.CATALOG, "20262027A", Map.of("missing", "term"));
        assertEquals("MAPPING_HEADER_NOT_FOUND", unknown.reviews().getFirst().reason());
        var encoding = ManualCsvRows.validate(new byte[]{(byte) 0xc3, 0x28},
                ManualCsvRows.Dataset.CATALOG, "20262027A", Map.of());
        assertEquals("INVALID_UTF8", encoding.reviews().getFirst().reason());
    }

    private ManualCsvRows.Preview validateCatalog(String csv) {
        return ManualCsvRows.validate(csv.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                ManualCsvRows.Dataset.CATALOG, "20262027A", Map.of());
    }

    private void run(Path csv, String dataset, String fetchedAt, String... options) throws Exception {
        List<String> arguments = new ArrayList<>(List.of("csv", "--file", csv.toString(), "--dataset", dataset,
                "--fetched-at", fetchedAt, "--data-dir", data.toString()));
        arguments.addAll(List.of(options));
        CurriculumImportCommand.main(arguments.toArray(String[]::new));
    }

    private JsonNode report() throws Exception {
        try (var files = Files.walk(data.resolve("reports"))) {
            var reports = files.filter(path -> path.getFileName().toString().equals("csv-preview.json")).toList();
            assertEquals(1, reports.size());
            return JSON.readTree(reports.getFirst().toFile());
        }
    }
}

package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CurriculumDraftCommandTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TIME = "2026-12-02T06:22:00Z";

    @TempDir
    Path data;

    @Test
    void convertsReviewedCsvAndKeepsOnlyTheRequestedPlan() throws Exception {
        Path csv = Files.writeString(data.resolve("plan.csv"), """
                gradeYear,major,planVersion,courseCode,courseName,credits,suggestedTerm,totalHours,labHours
                2026,演示专业,v1,001012,示例甲,3,1A,48,16
                2026,演示专业,v2,001022,示例乙,3,1A,48,16
                2026,其他专业,v1,001032,示例丙,3,1A,48,16
                """);
        runCsv(csv);
        Path preview = findFile("csv-preview.json");
        draft(preview, "v1");
        draft(preview, "v1");

        var request = readDraft();
        assertEquals(1, request.path("courses").size());
        assertEquals("CS-DEMO", request.path("majorCode").asText());
        assertEquals("V1", request.path("planVersion").asText());
        assertEquals("001012", request.at("/courses/0/courseCode").asText());
        assertEquals(16, request.at("/courses/0/hours/lab").asInt());
        assertEquals(2, request.at("/courses/0/sourceLocation/row").asInt());
        assertFalse(request.path("courses").get(0).has("major"));
        assertEquals(JSON.readTree(preview.toFile()).path("source"), request.path("source"));
    }

    @Test
    void convertsPublicHtmlNormalizedRowsUsingTheirSourceAndPosition() throws Exception {
        Path html = Files.writeString(data.resolve("plan.html"), """
                <meta charset="utf-8"><table>
                <tr><th>课程代码</th><th>课程名称</th><th>学分</th><th>建议学期</th><th>总学时</th></tr>
                <tr><td>001012</td><td>演示课程</td><td>3</td><td>1A</td><td>48</td></tr>
                </table>
                """);
        CurriculumImportCommand.main(new String[]{
                "--source-id", "dhu-public-plans", "--source-url", "https://xxgk.dhu.edu.cn/sample.htm",
                "--file", html.toString(), "--fetched-at", TIME, "--data-dir", data.toString(),
                "--grade-year", "2026", "--major", "演示专业", "--plan-version", "v1"
        });
        draft(findFile("import-summary.json"), "v1");

        var request = readDraft();
        assertEquals("dhu-public-plans", request.at("/source/sourceId").asText());
        assertEquals(1, request.at("/courses/0/sourceLocation/table").asInt());
        assertEquals(48, request.at("/courses/0/hours/total").asInt());
    }

    @Test
    void refusesToConvertABatchWithInvalidHours() throws Exception {
        Path csv = Files.writeString(data.resolve("plan.csv"), """
                gradeYear,major,planVersion,courseCode,courseName,credits,suggestedTerm,totalHours
                2026,演示专业,v1,001012,示例甲,3,1A,48
                2026,演示专业,v1,001022,示例乙,3,1A,-4
                """);
        runCsv(csv);
        Path preview = findFile("csv-preview.json");
        var report = JSON.readTree(preview.toFile());
        assertEquals("totalHours", report.at("/rejectedRecords/0/fields/0").asText());
        assertEquals(3, report.at("/rejectedRecords/0/line").asInt());
        assertThrows(IllegalArgumentException.class, () -> draft(preview, "v1"));
    }

    private void runCsv(Path csv) throws Exception {
        CurriculumImportCommand.main(new String[]{"csv", "--dataset", "curriculum", "--file", csv.toString(),
                "--fetched-at", TIME, "--data-dir", data.toString()});
    }

    private void draft(Path report, String version) throws Exception {
        CurriculumImportCommand.main(new String[]{"curriculum-draft", "--report", report.toString(),
                "--grade-year", "2026", "--major", "演示专业", "--major-code", "CS-DEMO",
                "--plan-version", version, "--data-dir", data.toString()});
    }

    private Path findFile(String name) throws Exception {
        try (var files = Files.walk(data.resolve("reports"))) {
            var matching = files.filter(path -> path.getFileName().toString().matches(name)).toList();
            assertEquals(1, matching.size());
            return matching.getFirst();
        }
    }

    private JsonNode readDraft() throws Exception {
        return JSON.readTree(findFile("curriculum-draft-[0-9a-f]{64}\\.json").toFile());
    }
}

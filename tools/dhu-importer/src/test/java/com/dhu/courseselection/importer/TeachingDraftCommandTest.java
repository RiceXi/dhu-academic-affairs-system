package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TeachingDraftCommandTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TIME = "2026-12-02T15:17:33Z";
    private static final String RAW_ID = "dhu/sections.html";
    private static final String HTML = """
            <meta charset="utf-8">
            <table>
              <tr><th>课程代码</th><th>课程名称</th><th>学院</th><th>选课序号</th><th>班级序号</th>
                  <th>允许最大人数</th><th>申请人数</th><th>已录人数</th><th>建议优选专业</th><th>任课教师</th>
                  <th>上课周次</th><th>上课时间</th><th>上课地点</th></tr>
              <tr><td>010011</td><td>演示课程</td><td>演示学院</td><td>000031</td><td>1</td>
                  <td>90</td><td>50</td><td>60</td><td>示例方向</td><td>合成姓名</td>
                  <td colspan="3"><table>
                    <tr><td>1-16周(单周)</td><td>周一.5.6节</td><td>测试101</td></tr>
                    <tr><td>3-18周</td><td>周三.1.2节</td><td></td></tr>
                    <tr><td>2-16双周</td><td>周四.3.4节</td><td>测试102</td></tr>
                  </table></td></tr>
              <tr><td>010011</td><td>演示课程</td><td>演示学院</td><td>000032</td><td>2</td>
                  <td>60</td><td>0</td><td>4</td><td></td><td></td><td></td><td></td><td></td></tr>
            </table>
            """;

    @TempDir
    Path data;

    @Test
    void convertsOfficialNestedMeetingsAndKeepsUnavailableDataEmpty() throws Exception {
        Path raw = sourceHtml(HTML);
        preview(raw, true);
        Path report = find("offering-preview.json");
        draft(report, RAW_ID);
        var output = readDraft();
        assertEquals("20262027A", output.path("termCode").asText());
        assertEquals("DEMO-DEP", output.path("departmentCode").asText());
        assertEquals(new ObjectMapper().readTree(report.toFile()).path("contentHash"), output.at("/source/contentHash"));
        assertEquals(RAW_ID, output.at("/source/rawFileId").asText());
        var section = output.at("/classes/0");
        assertEquals("000031", section.path("selectionNo").asText());
        assertEquals(60, section.path("enrolledCount").asInt());
        assertEquals("示例方向", section.path("majorPriority").asText());
        assertTrue(section.path("teacherCodes").isEmpty());
        assertEquals(3, section.path("meetings").size());
        assertEquals("ODD", section.at("/meetings/0/weekPattern").asText());
        assertTrue(section.at("/meetings/1/room").isNull());
        assertEquals("EVEN", section.at("/meetings/2/weekPattern").asText());
        assertEquals(2, section.at("/meetings/2/firstWeek").asInt());
        assertEquals(16, section.at("/meetings/2/lastWeek").asInt());
        assertTrue(output.at("/classes/1/meetings").isEmpty());
        assertFalse(output.toString().contains("合成姓名"));
    }

    @Test
    void refusesIncompleteSnapshotsAndMismatchedRawFiles() throws Exception {
        Path raw = sourceHtml(HTML);
        preview(raw, false);
        assertThrows(IllegalArgumentException.class, () -> draft(find("offering-preview.json"), RAW_ID));
        preview(raw, true);
        Path report = reports().stream().filter(file -> file.getFileName().toString().equals("offering-preview.json"))
                .filter(file -> {
                    try {
                        return JSON.readTree(file.toFile()).path("completeFor").size() == 1;
                    } catch (java.io.IOException exception) {
                        throw new java.io.UncheckedIOException(exception);
                    }
                }).findFirst().orElseThrow();
        Files.writeString(raw, HTML.replace("测试101", "测试103"));
        assertThrows(IllegalArgumentException.class, () -> draft(report, RAW_ID));
    }

    @Test
    void convertsTheExistingManualTeachingClassCsvFormat() throws Exception {
        Path csv = Files.writeString(data.resolve("sections.csv"), """
                courseCode,courseName,selectionNo,capacity,weeks,dayOfWeek,periods,room,teacherCode
                010011,演示课程,000031,90,1-16周,4,5.6,测试101,T001
                """);
        CurriculumImportCommand.main(new String[]{"csv", "--file", csv.toString(), "--dataset", "classes",
                "--term", "20262027A", "--data-dir", data.toString(), "--fetched-at", TIME});
        draft(find("csv-preview.json"), null);
        var output = readDraft();
        assertEquals("manual-csv", output.at("/source/sourceId").asText());
        assertEquals("T001", output.at("/classes/0/teacherCodes/0").asText());
        assertEquals(4, output.at("/classes/0/meetings/0/dayOfWeek").asInt());
    }

    private Path sourceHtml(String content) throws Exception {
        return Files.writeString(Files.createDirectories(data.resolve("raw/dhu")).resolve("sections.html"), content);
    }

    private void preview(Path raw, boolean complete) throws Exception {
        var args = new ArrayList<>(List.of("offerings", "--file", raw.toString(), "--term", "20262027A",
                "--data-dir", data.toString(), "--fetched-at", TIME, "--scope", "course-010011"));
        if (complete) args.addAll(List.of("--complete", "classes"));
        CurriculumImportCommand.main(args.toArray(String[]::new));
    }

    private void draft(Path report, String rawId) throws Exception {
        var args = new ArrayList<>(List.of("teaching-draft", "--report", report.toString(), "--course-code", "010011",
                "--department-code", "DEMO-DEP", "--data-dir", data.toString()));
        if (rawId != null) args.addAll(List.of("--raw-file-id", rawId));
        CurriculumImportCommand.main(args.toArray(String[]::new));
    }

    private List<Path> reports() throws Exception {
        try (var paths = Files.walk(data.resolve("reports"))) {
            return paths.filter(Files::isRegularFile).toList();
        }
    }

    private Path find(String name) throws Exception {
        return reports().stream().filter(file -> file.getFileName().toString().matches(name)).findFirst().orElseThrow();
    }

    private JsonNode readDraft() throws Exception {
        return JSON.readTree(find("teaching-draft-[0-9a-f]{64}\\.json").toFile());
    }
}

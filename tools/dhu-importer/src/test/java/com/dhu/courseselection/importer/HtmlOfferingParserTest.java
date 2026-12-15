package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HtmlOfferingParserTest {
    private static final String TERM = "20262027A";
    private static final String CATALOG = """
            <table>
              <tr><th>课程名称</th><th>课程代码</th><th>学分</th><th>开课学院</th></tr>
              <tr><td>演示课程</td><td>010001</td><td>0.5</td><td>演示学院</td></tr>
            </table>
            """;
    private static final String SECTION = """
            <table>
              <tr><th>选课序号</th><th>课程编号</th><th>课程名称</th><th>最大/申请/已录</th>
                  <th>任课教师</th><th>上课周次</th><th>上课时间</th><th>上课地点</th></tr>
              <tr><td>000031</td><td>010001</td><td>演示课程</td><td>100/166/100</td>
                  <td>合成姓名</td><td>1-16周</td><td>周一.2.3.4节</td><td>测试101</td></tr>
            </table>
            """;

    @Test
    void readsBothVisibleFormatsWithoutConfusingCourseAndSectionCodes() throws Exception {
        var result = parse(CATALOG + SECTION);
        assertEquals(List.of("010001"), result.catalog().stream().map(HtmlOfferingParser.Course::courseCode).toList());
        assertEquals(new BigDecimal("0.5"), result.catalog().getFirst().credits());
        assertEquals("演示学院", result.catalog().getFirst().department());
        assertTrue(result.reviewItems().isEmpty());

        var section = result.classes().getFirst();
        assertEquals("000031", section.selectionNo());
        assertEquals("", section.classNo());
        assertEquals("010001", section.courseCode());
        assertEquals(new HtmlOfferingParser.Counts(100, 166, 100), section.counts());
        assertEquals(new HtmlOfferingParser.Weeks(1, 16, "ALL"), section.weeks());
        assertEquals(new HtmlOfferingParser.Schedule(1, List.of(2, 3, 4)), section.schedule());
        assertEquals("测试101", section.room());
        assertEquals("", section.teacherCode());
        assertEquals(new HtmlOfferingParser.Location(2, 2), section.sourceLocation());
    }

    @Test
    void flagsSectionsWithoutSeparateCourseCodesAndRejectsAmbiguousMeetings() throws Exception {
        String incomplete = SECTION.replace("<th>课程编号</th>", "").replace("<td>010001</td>", "")
                .replace("100/166/100", "10/166/100").replace("周一.2.3.4节", "周一.2节、周三.3节");
        var result = parse(incomplete);
        assertTrue(result.classes().isEmpty());
        assertEquals("INCOMPLETE_HEADER", result.reviewItems().getFirst().reason());
        assertEquals(List.of("courseCode", "capacityCounts", "schedule"), result.reviewItems().getLast().fields());

        String additional = SECTION.replace("<th>上课地点</th>", "<th>上课地点</th><th>上课时间2</th>")
                .replace("<td>测试101</td>", "<td>测试101</td><td>周五.2节</td>");
        assertEquals(List.of("additionalMeeting"), parse(additional).reviewItems().getFirst().fields());
    }

    @ParameterizedTest
    @CsvSource({
            "2-16双周, 2, 16, EVEN",
            "1-15单周, 1, 15, ODD",
            "2-16周(双), 2, 16, EVEN",
            "1-16周(单周), 1, 16, ODD",
            "2双周, 2, 2, EVEN"
    })
    void acceptsOfficialAndParenthesizedWeekParity(String notation, int first, int last, String pattern)
            throws Exception {
        var result = parse(SECTION.replace("1-16周", notation));
        assertTrue(result.reviewItems().isEmpty());
        assertEquals(new HtmlOfferingParser.Weeks(first, last, pattern), result.classes().getFirst().weeks());
    }

    @ParameterizedTest
    @ValueSource(strings = {"3双周", "2单周", "16-2双周", "2-16双周(单)"})
    void flagsInvalidWeekParity(String notation) throws Exception {
        var result = parse(SECTION.replace("1-16周", notation));
        assertTrue(result.classes().isEmpty());
        assertEquals(List.of("weeks"), result.reviewItems().getFirst().fields());
    }

    @Test
    void mapsNamedAndDisjointWeeksAndSortsExplicitPeriods() throws Exception {
        var named = parse(SECTION.replace("1-16周", "第4周"));
        assertEquals(new HtmlOfferingParser.Weeks(4, 4, "ALL"), named.classes().getFirst().weeks());

        var result = parse(SECTION.replace("1-16周", "1-3，5、7-9周")
                .replace("周一.2.3.4节", "周一.4.2.3节"));
        var section = result.classes().getFirst();
        var schedule = new HtmlOfferingParser.Schedule(1, List.of(2, 3, 4));
        assertTrue(result.reviewItems().isEmpty());
        assertEquals(new HtmlOfferingParser.Weeks(1, 3, "ALL"), section.weeks());
        assertEquals(schedule, section.schedule());
        assertEquals(List.of(
                new HtmlOfferingParser.Meeting(new HtmlOfferingParser.Weeks(5, 5, "ALL"), schedule, "测试101"),
                new HtmlOfferingParser.Meeting(new HtmlOfferingParser.Weeks(7, 9, "ALL"), schedule, "测试101")),
                section.additionalMeetings());
        assertEquals(new HtmlOfferingParser.Location(1, 2), section.sourceLocation());
    }

    @Test
    void collapsesExactNestedDuplicatesButRejectsPartiallyOverlappingMeetings() throws Exception {
        String first = "<tr><td>1-3,5-9周</td><td>周一.2.3节</td><td>测试101</td></tr>";
        String duplicate = "<tr><td>1-3,5-9周</td><td>周一.3.2节</td><td>测试101</td></tr>";
        var result = parse(nested(first + duplicate));
        assertTrue(result.reviewItems().isEmpty());
        var section = result.classes().getFirst();
        assertEquals(new HtmlOfferingParser.Weeks(1, 3, "ALL"), section.weeks());
        assertEquals(List.of(new HtmlOfferingParser.Meeting(new HtmlOfferingParser.Weeks(5, 9, "ALL"),
                        new HtmlOfferingParser.Schedule(1, List.of(2, 3)), "测试101")),
                section.additionalMeetings());

        var overlap = parse(nested(first
                + "<tr><td>2-6周</td><td>周一.3.4节</td><td>测试101</td></tr>"));
        assertTrue(overlap.classes().isEmpty());
        assertEquals(List.of("nestedMeetings"), overlap.reviewItems().getFirst().fields());
    }

    @Test
    void retainsReviewForMissingPeriodsInvalidCountsAndOverlappingWeekRanges() throws Exception {
        assertEquals(List.of("schedule"), parse(SECTION.replace("周一.2.3.4节", "周一节"))
                .reviewItems().getFirst().fields());
        assertEquals(List.of("schedule"), parse(SECTION.replace("周一.2.3.4节", "周一.2.3.2节"))
                .reviewItems().getFirst().fields());
        assertEquals(List.of("weeks"), parse(SECTION.replace("1-16周", "1-4,3-6周"))
                .reviewItems().getFirst().fields());
        assertEquals(List.of("capacityCounts"), parse(SECTION.replace("100/166/100", "100/166/101"))
                .reviewItems().getFirst().fields());
        assertEquals(List.of("capacityCounts"), parse(SECTION.replace("100/166/100", "100/0/-1"))
                .reviewItems().getFirst().fields());
    }

    private String nested(String rows) {
        return SECTION.replace("<td>1-16周</td><td>周一.2.3.4节</td><td>测试101</td>",
                "<td colspan='3'><table>" + rows + "</table></td>");
    }

    @Test
    void flagsConflictingAcademicTermAndDuplicateSection() throws Exception {
        var duplicate = parse(SECTION + SECTION);
        assertEquals(1, duplicate.classes().size());
        assertEquals("DUPLICATE_CLASS", duplicate.reviewItems().getFirst().reason());

        String wrongTerm = SECTION.replace("<th>选课序号</th>", "<th>学期</th><th>选课序号</th>")
                .replace("<td>000031</td>", "<td>20262027B</td><td>000031</td>");
        assertEquals(List.of("term"), parse(wrongTerm).reviewItems().getFirst().fields());
    }

    @Test
    void writesOneOfflinePreviewAndReusesItsProvenance(@TempDir Path data) throws Exception {
        Path input = Files.writeString(data.resolve("sample.html"), CATALOG + SECTION);
        String[] arguments = {"offerings", "--file", input.toString(), "--term", TERM.toLowerCase(java.util.Locale.ROOT),
                "--fetched-at", "2026-12-02T06:15:00Z", "--data-dir", data.toString()};
        CurriculumImportCommand.main(arguments);
        arguments[6] = "2026-12-02T06:16:00Z";
        CurriculumImportCommand.main(arguments);

        List<Path> reports;
        try (var paths = Files.walk(data.resolve("reports"))) {
            reports = paths.filter(path -> path.getFileName().toString().equals("offering-preview.json")).toList();
        }
        assertEquals(1, reports.size());
        String serialized = Files.readString(reports.getFirst());
        assertFalse(serialized.contains("合成姓名"));
        var preview = new ObjectMapper().readTree(serialized);
        assertEquals("2026-12-02T06:15:00Z", preview.path("fetchedAt").asText());
        assertEquals(TERM, preview.path("term").asText());
        assertTrue(preview.path("contentHash").asText().matches("[0-9a-f]{64}"));
        assertEquals("000031", preview.at("/result/classes/0/selectionNo").asText());
    }

    private HtmlOfferingParser.Result parse(String html) throws Exception {
        return new HtmlOfferingParser().parse(html.getBytes(StandardCharsets.UTF_8), TERM);
    }
}

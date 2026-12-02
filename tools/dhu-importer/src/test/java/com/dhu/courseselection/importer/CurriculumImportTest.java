package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static com.dhu.courseselection.importer.PublicCurriculumSource.SourceFormat.HTML;
import static com.dhu.courseselection.importer.PublicCurriculumSource.SourceFormat.PDF;
import static org.junit.jupiter.api.Assertions.*;

class CurriculumImportTest {
    private static final Instant FETCHED_AT = Instant.parse("2026-12-02T00:15:00Z");
    private static final String HTML_INPUT = """
            <table>
              <tr><th>课程类别</th><th>课程编号</th><th>课程名称</th><th>学分</th><th>1A</th><th>1B</th></tr>
              <tr><td rowspan="3">学科基础</td><td>001001</td><td>测试课程甲</td><td>2.5</td><td>✓</td><td></td></tr>
              <tr><td></td><td>测试课程乙</td><td>未知</td><td></td><td></td></tr>
              <tr><td>001003</td><td>测试课程丙</td><td>1</td><td>✓</td><td>✓</td></tr>
            </table>
            """;
    private static final CurriculumRows.Context DEFAULTS = new CurriculumRows.Context("2026", "演示专业", "2026.1");

    @TempDir
    Path data;

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void stagesHtmlWithRowspanAndReportsMissingOrAmbiguousValues() throws Exception {
        var source = new PublicCurriculumSource("dhu-public-plans", URI.create("https://xxgk.dhu.edu.cn/example.htm"));
        var document = new PublicCurriculumSource.Document(source, FETCHED_AT, HTML,
                HTML_INPUT.getBytes(StandardCharsets.UTF_8));
        var result = new CurriculumImport(data).stage(document, DEFAULTS);

        assertEquals(1, result.acceptedRows());
        assertEquals(2, result.reviewItems());
        var summary = json.readTree(result.report().toFile());
        assertEquals("REVIEW_REQUIRED", summary.path("status").asText());
        var row = json.readTree(Files.readString(staged(result)));
        assertEquals("001001", row.path("courseCode").asText());
        assertEquals("1A", row.path("suggestedTerm").asText());
        assertEquals("学科基础", row.path("category").asText());
        assertEquals(2, row.at("/sourceLocation/row").asInt());
        assertEquals(1, row.at("/sourceLocation/table").asInt());
        assertEquals(FETCHED_AT.toString(), row.at("/source/fetchedAt").asText());
        assertEquals(source.uri().toString(), row.at("/source/sourceUrl").asText());
        assertTrue(row.at("/source/contentHash").asText().matches("[a-f0-9]{64}"));
        assertArrayEquals(document.bytes(), Files.readAllBytes(data.resolve("raw")
                .resolve(row.at("/source/rawFileId").asText())));

        var rejected = json.readTree(result.report().resolveSibling("rejected-records.json").toFile());
        assertEquals(3, rejected.get(0).at("/sourceLocation/row").asInt());
        assertEquals("[\"courseCode\",\"credits\",\"suggestedTerm\"]",
                rejected.get(0).path("fields").toString());
        assertEquals("[\"suggestedTerm\"]", rejected.get(1).path("fields").toString());
    }

    @Test
    void repeatUsesTheSameBatchAndRebuildsAMissingOutput() throws Exception {
        var source = new PublicCurriculumSource("dhu-public-plans", URI.create("https://xxgk.dhu.edu.cn/example.htm"));
        byte[] content = HTML_INPUT.getBytes(StandardCharsets.UTF_8);
        var importer = new CurriculumImport(data);
        var first = importer.stage(new PublicCurriculumSource.Document(source, FETCHED_AT, HTML, content), DEFAULTS);
        var later = new PublicCurriculumSource.Document(source, FETCHED_AT.plusSeconds(40), HTML, content);

        var repeated = importer.stage(later, DEFAULTS);
        assertTrue(repeated.reused());
        assertEquals(first.report(), repeated.report());
        Files.delete(staged(first));

        var rebuilt = importer.stage(later, DEFAULTS);
        assertFalse(rebuilt.reused());
        assertEquals(first.report(), rebuilt.report());
        assertEquals(FETCHED_AT.toString(), json.readTree(staged(rebuilt).toFile()).at("/source/fetchedAt").asText());

        byte[] revised = HTML_INPUT.replace("测试课程甲", "测试课程改版").getBytes(StandardCharsets.UTF_8);
        var next = importer.stage(new PublicCurriculumSource.Document(source, FETCHED_AT, HTML, revised), DEFAULTS);
        assertNotEquals(first.report(), next.report());
        assertEquals("测试课程甲", json.readTree(staged(first).toFile()).path("courseName").asText());
    }

    @Test
    void parsesTextPdfWithPageLocationAndFlagsPagesWithoutATextLayer() throws Exception {
        var source = new PublicCurriculumSource("dhu-selection-handbook", URI.create("https://jw.dhu.edu.cn/example.pdf"));
        var document = new PublicCurriculumSource.Document(source, FETCHED_AT, PDF, syntheticPdf());
        var result = new CurriculumImport(data).stage(document, DEFAULTS);

        assertEquals(1, result.acceptedRows());
        assertEquals(2, result.reviewItems());
        var row = json.readTree(staged(result).toFile());
        assertEquals("000101", row.path("courseCode").asText());
        assertEquals("Demo Course", row.path("courseName").asText());
        assertEquals("1B", row.path("suggestedTerm").asText());
        assertEquals(1, row.at("/sourceLocation/page").asInt());
        var rejected = json.readTree(result.report().resolveSibling("rejected-records.json").toFile());
        var incomplete = rejected.valueStream()
                .filter(item -> item.path("reason").asText().equals("MISSING_OR_INVALID_FIELDS"))
                .findFirst().orElseThrow();
        assertEquals("[\"suggestedTerm\"]", incomplete.path("fields").toString());
        var unsearchable = rejected.valueStream()
                .filter(item -> item.path("reason").asText().equals("PDF_TEXT_LAYER_MISSING"))
                .findFirst().orElseThrow();
        assertEquals(2, unsearchable.at("/sourceLocation/page").asInt());
    }

    @Test
    void doesNotAcceptRowsWithUnknownPlanContext() throws Exception {
        var source = new PublicCurriculumSource("dhu-public-plans", URI.create("https://xxgk.dhu.edu.cn/example.htm"));
        var document = new PublicCurriculumSource.Document(source, FETCHED_AT, HTML,
                HTML_INPUT.getBytes(StandardCharsets.UTF_8));
        var result = new CurriculumImport(data).stage(document, new CurriculumRows.Context(null, null, null));

        assertEquals(0, result.acceptedRows());
        assertEquals(3, result.reviewItems());
        var rejected = json.readTree(result.report().resolveSibling("rejected-records.json").toFile());
        assertEquals("[\"gradeYear\",\"major\",\"planVersion\"]", rejected.get(0).path("fields").toString());
    }

    @Test
    void reportsAttachmentsEmbeddedInOfficialHtmlWithoutFollowingThem() throws Exception {
        var source = new PublicCurriculumSource("dhu-public-plans", URI.create("https://xxgk.dhu.edu.cn/example.htm"));
        byte[] article = """
                <div class="wp_pdf_player" pdfsrc="/files/sample.pdf"></div>
                <a href="https://external.example/sample.pdf">External link</a>
                """.getBytes(StandardCharsets.UTF_8);
        var result = new CurriculumImport(data).stage(
                new PublicCurriculumSource.Document(source, FETCHED_AT, HTML, article), DEFAULTS
        );

        assertEquals(0, result.acceptedRows());
        assertEquals(1, result.reviewItems());
        var summary = json.readTree(result.report().toFile());
        assertEquals("[\"https://xxgk.dhu.edu.cn/files/sample.pdf\"]", summary.path("attachmentUrls").toString());
        var rejected = json.readTree(result.report().resolveSibling("rejected-records.json").toFile());
        assertEquals("HTML_REFERENCES_PDF", rejected.get(0).path("reason").asText());
    }

    @Test
    void rejectsUnregisteredOrSessionBearingSourceUrls() {
        assertThrows(IllegalArgumentException.class, () -> new PublicCurriculumSource(
                "dhu-public-plans", URI.create("https://jwgl.dhu.edu.cn/example.htm")));
        assertThrows(IllegalArgumentException.class, () -> new PublicCurriculumSource(
                "dhu-public-plans", URI.create("https://xxgk.dhu.edu.cn/example.htm?preview=1")));
    }

    private Path staged(CurriculumImport.Result result) {
        return data.resolve("normalized/dhu").resolve(result.report().getParent().getFileName())
                .resolve("curriculum-courses.jsonl");
    }

    private byte[] syntheticPdf() throws IOException {
        var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        try (var pdf = new PDDocument(); var output = new ByteArrayOutputStream()) {
            var tablePage = new PDPage();
            pdf.addPage(tablePage);
            pdf.addPage(new PDPage());
            try (var content = new PDPageContentStream(pdf, tablePage)) {
                drawRow(content, font, 720, "CourseCode", "CourseName", "Credits", "SuggestedTerm");
                drawRow(content, font, 690, "000101", "Demo Course", "2.5", "1B");
                drawRow(content, font, 660, "000102", "Incomplete Course", "1.5", "");
            }
            pdf.save(output);
            return output.toByteArray();
        }
    }

    private void drawRow(PDPageContentStream content, PDType1Font font, float y, String... cells)
            throws IOException {
        float[] columns = {45, 170, 345, 445};
        for (int index = 0; index < cells.length; index++) {
            content.beginText();
            content.setFont(font, 11);
            content.newLineAtOffset(columns[index], y);
            content.showText(cells[index]);
            content.endText();
        }
    }
}

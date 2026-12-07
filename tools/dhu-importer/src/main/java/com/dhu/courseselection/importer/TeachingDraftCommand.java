package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static com.dhu.courseselection.importer.CurriculumImportCommand.require;

final class TeachingDraftCommand {
    private static final Set<String> OPTIONS = Set.of(
            "--report", "--course-code", "--department-code", "--raw-file-id", "--data-dir"
    );
    private static final ObjectMapper JSON = new ObjectMapper();

    private TeachingDraftCommand() {
    }

    static void run(String[] args) throws IOException {
        var options = CurriculumImportCommand.parse(args, OPTIONS);
        Path reportFile = Path.of(require(options, "--report"));
        Path data = Path.of(options.getOrDefault("--data-dir", "data")).toAbsolutePath();
        String courseCode = require(options, "--course-code").toUpperCase(Locale.ROOT);
        String department = require(options, "--department-code").toUpperCase(Locale.ROOT);
        if (!CurriculumRows.courseCode(courseCode) || !department.matches("[A-Z0-9][A-Z0-9._-]{0,39}")) {
            throw new IllegalArgumentException("Expected a course code and a T05 department code");
        }

        Batch batch = switch (reportFile.getFileName().toString()) {
            case "offering-preview.json" -> html(reportFile, data, require(options, "--raw-file-id"));
            case "csv-preview.json" -> csv(reportFile);
            default -> throw new IllegalArgumentException("Expected an offering-preview.json or csv-preview.json report");
        };
        if (!batch.batchId().matches("[0-9a-f]{64}") || !batch.term().matches("[A-Z0-9][A-Z0-9._-]{0,39}")) {
            throw new IllegalArgumentException("Report batch ID or term is invalid");
        }
        var selected = batch.classes().stream().filter(row -> row.courseCode().equals(courseCode))
                .sorted(Comparator.comparing(HtmlOfferingParser.TeachingClass::preferredKey)).toList();
        if (selected.isEmpty() || selected.size() > 500
                || selected.stream().map(HtmlOfferingParser.TeachingClass::courseName).distinct().count() != 1
                || selected.stream().map(HtmlOfferingParser.TeachingClass::department).filter(name -> !name.isEmpty())
                        .distinct().count() > 1) {
            throw new IllegalArgumentException("Expected one course with a consistent name, department and 1 to 500 classes");
        }

        var request = JSON.createObjectNode().put("termCode", batch.term()).put("courseCode", courseCode)
                .put("courseName", selected.getFirst().courseName()).put("departmentCode", department);
        request.set("source", JSON.valueToTree(batch.source()));
        var classes = request.putArray("classes");
        selected.forEach(section -> section(classes.addObject(), section));
        String hash = CurriculumImport.sha256(JSON.writeValueAsBytes(request));
        Path output = data.resolve("reports/dhu").resolve(batch.batchId()).resolve("teaching-draft-" + hash + ".json");
        CurriculumImport.writeAtomically(output, temporary -> JSON.writerWithDefaultPrettyPrinter()
                .writeValue(temporary.toFile(), request));
        System.out.printf("%s | classes=%d%n", output, selected.size());
    }

    private static Batch html(Path report, Path data, String rawFileId) throws IOException {
        var preview = OfferingImportCommand.readPreview(report);
        if (!preview.completeFor().contains(HtmlOfferingParser.Dataset.CLASSES)
                || !preview.result().reviewItems().isEmpty() || preview.scope().isEmpty()) {
            throw new IllegalArgumentException("Expected an HTML report with complete teaching classes and no review items");
        }
        if (!rawFileId.matches("[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*")
                || List.of(rawFileId.split("/")).stream().anyMatch(part -> part.equals(".") || part.equals(".."))) {
            throw new IllegalArgumentException("--raw-file-id must be a file ID relative to the raw data directory");
        }
        Path rawRoot = data.resolve("raw").toRealPath();
        Path raw = rawRoot.resolve(rawFileId).toRealPath();
        if (!raw.startsWith(rawRoot) || !Files.isRegularFile(raw) || Files.size(raw) > 20 * 1024 * 1024
                || !CurriculumImport.sha256(Files.readAllBytes(raw)).equals(preview.contentHash())) {
            throw new IllegalArgumentException("Raw HTML does not match the hash in the preview");
        }
        var source = new CurriculumImport.Provenance(preview.sourceId(), preview.sourceUrl(), preview.fetchedAt(),
                preview.contentHash(), preview.parserVersion(), rawFileId);
        return new Batch(preview.batchId(), preview.term(), source, preview.result().classes());
    }

    private static Batch csv(Path reportFile) throws IOException {
        var report = JSON.readTree(reportFile.toFile());
        if (!report.path("dataset").asText().equals("classes") || !report.path("status").asText().equals("STAGED")
                || report.path("reviewItems").asInt(-1) != 0 || !report.path("records").isArray()
                || report.path("records").size() != report.path("acceptedRows").asInt(-1)
                || !report.path("source").isObject()) {
            throw new IllegalArgumentException("Expected a staged teaching-class CSV report with no pending reviews");
        }
        List<HtmlOfferingParser.TeachingClass> classes = new ArrayList<>();
        for (JsonNode row : report.path("records")) {
            classes.add(JSON.treeToValue(row, HtmlOfferingParser.TeachingClass.class));
        }
        var source = JSON.treeToValue(report.path("source"), CurriculumImport.Provenance.class);
        return new Batch(report.path("batchId").asText(), report.path("effectiveTerm").asText(), source, classes);
    }

    private static void section(ObjectNode node, HtmlOfferingParser.TeachingClass course) {
        node.put("selectionNo", absentIfBlank(course.selectionNo())).put("classNo", absentIfBlank(course.classNo()))
                .put("capacity", course.counts().capacity()).put("appliedCount", course.counts().applied())
                .put("enrolledCount", course.counts().enrolled()).put("majorPriority", absentIfBlank(course.majorPriority()));
        node.set("sourceLocation", JSON.valueToTree(course.sourceLocation()));
        var teachers = node.putArray("teacherCodes");
        if (!course.teacherCode().isEmpty()) teachers.add(course.teacherCode());
        node.putArray("majorCodes");
        var meetings = node.putArray("meetings");
        if (course.weeks() != null && course.schedule() != null) {
            meeting(meetings, new HtmlOfferingParser.Meeting(course.weeks(), course.schedule(), course.room()));
        }
        course.additionalMeetings().forEach(value -> meeting(meetings, value));
    }

    private static void meeting(ArrayNode meetings, HtmlOfferingParser.Meeting value) {
        var row = meetings.addObject().put("firstWeek", value.weeks().first()).put("lastWeek", value.weeks().last())
                .put("weekPattern", value.weeks().pattern()).put("dayOfWeek", value.schedule().dayOfWeek())
                .put("room", absentIfBlank(value.room()));
        row.set("periods", JSON.valueToTree(value.schedule().periods()));
    }

    private static String absentIfBlank(String value) {
        return value.isBlank() ? null : value;
    }

    private record Batch(String batchId, String term, CurriculumImport.Provenance source,
                         List<HtmlOfferingParser.TeachingClass> classes) {
    }
}

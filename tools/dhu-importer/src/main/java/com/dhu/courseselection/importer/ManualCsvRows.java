package com.dhu.courseselection.importer;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

import static com.dhu.courseselection.importer.CurriculumRows.clean;

final class ManualCsvRows {
    private ManualCsvRows() {
    }

    static Preview validate(byte[] input, Dataset dataset, String term, Map<String, String> mapping) {
        var csv = ManualCsvReader.read(input);
        List<Review> reviews = new ArrayList<>();
        if (csv.problem() != null) {
            reviews.add(new Review(csv.problem().line(), csv.problem().reason(), List.of()));
        }
        if (csv.rows().isEmpty()) {
            if (reviews.isEmpty()) reviews.add(new Review(1, "MISSING_HEADER", List.of()));
            return new Preview(List.of(), reviews);
        }
        if (dataset == Dataset.CURRICULUM) {
            return curriculum(csv.rows(), mapping, reviews);
        }
        return offerings(csv.rows(), dataset, term, mapping, reviews);
    }

    private static Preview curriculum(List<ManualCsvReader.Row> csv, Map<String, String> mapping,
                                      List<Review> reviews) {
        var required = List.of(CurriculumRows.Field.GRADE_YEAR, CurriculumRows.Field.MAJOR,
                CurriculumRows.Field.PLAN_VERSION, CurriculumRows.Field.COURSE_CODE, CurriculumRows.Field.COURSE_NAME,
                CurriculumRows.Field.CREDITS, CurriculumRows.Field.SUGGESTED_TERM);
        var rows = mapRows(csv, mapping, CurriculumRows.Field.class, CurriculumRows.Field::fromHeader,
                fields -> fields.containsAll(required), reviews);
        if (rows.isEmpty()) return new Preview(List.of(), reviews);
        var candidates = rows.stream().map(row -> new CurriculumRows.Candidate(
                new CurriculumRows.Location(null, null, row.line()), row.fields())).toList();
        var result = CurriculumRows.validate(new CurriculumRows.Parsed(candidates, List.of()),
                new CurriculumRows.Context("", "", ""));
        result.reviewItems().forEach(item -> reviews.add(new Review(
                item.sourceLocation().row(), item.reason(), item.fields())));

        var seen = new HashSet<PlanCourseKey>();
        List<CurriculumRows.Course> records = new ArrayList<>();
        for (var course : result.courses()) {
            var key = new PlanCourseKey(course.gradeYear(), course.major(), course.planVersion(), course.courseCode());
            if (seen.add(key)) {
                records.add(course);
            } else {
                reviews.add(new Review(course.sourceLocation().row(), "DUPLICATE_PLAN_COURSE",
                        List.of("gradeYear", "major", "planVersion", "courseCode")));
            }
        }
        return new Preview(records, reviews);
    }

    private static Preview offerings(List<ManualCsvReader.Row> csv, Dataset dataset, String term,
                                     Map<String, String> mapping, List<Review> reviews) {
        boolean teachingClasses = dataset == Dataset.CLASSES;
        var rows = mapRows(csv, mapping, HtmlOfferingParser.Column.class, HtmlOfferingParser.Column::csvHeader,
                fields -> HtmlOfferingParser.isClassTable(fields) == teachingClasses
                        && HtmlOfferingParser.hasRequiredColumns(fields), reviews);
        if (rows.isEmpty()) return new Preview(List.of(), reviews);
        var input = rows.stream().map(row -> new HtmlOfferingParser.InputRow(
                new HtmlOfferingParser.Location(null, row.line()), row.fields())).toList();
        var result = new HtmlOfferingParser().validateRows(input, term, teachingClasses
                ? HtmlOfferingParser.Dataset.CLASSES : HtmlOfferingParser.Dataset.CATALOG);
        result.reviewItems().forEach(item -> reviews.add(new Review(
                item.sourceLocation().row(), item.reason(), item.fields())));
        return new Preview(teachingClasses ? result.classes() : result.catalog(), reviews);
    }

    private static <F extends Enum<F>> List<MappedRow<F>> mapRows(
            List<ManualCsvReader.Row> csv, Map<String, String> mapping, Class<F> type,
            Function<String, F> resolve, Predicate<List<F>> validHeader, List<Review> reviews
    ) {
        var header = csv.getFirst();
        var remaining = new HashSet<>(mapping.keySet());
        var seen = new HashSet<F>();
        var columns = new ArrayList<F>();
        boolean invalid = false;
        for (String cell : header.cells()) {
            String name = clean(cell);
            remaining.remove(name);
            F column = resolve.apply(mapping.getOrDefault(name, name));
            columns.add(column);
            if (column == null && mapping.containsKey(name)) {
                reviews.add(new Review(header.line(), "UNKNOWN_MAPPING_TARGET", List.of()));
                invalid = true;
            } else if (column != null && !seen.add(column)) {
                reviews.add(new Review(header.line(), "DUPLICATE_HEADER_FIELD", List.of(column.name())));
                invalid = true;
            }
        }
        if (!remaining.isEmpty()) {
            reviews.add(new Review(header.line(), "MAPPING_HEADER_NOT_FOUND", List.of()));
            invalid = true;
        }
        if (!validHeader.test(columns)) {
            reviews.add(new Review(header.line(), "MISSING_REQUIRED_COLUMNS", List.of()));
            invalid = true;
        }
        if (invalid) return List.of();

        List<MappedRow<F>> records = new ArrayList<>();
        for (var row : csv.subList(1, csv.size())) {
            if (row.cells().size() != columns.size()) {
                reviews.add(new Review(row.line(), "COLUMN_COUNT_MISMATCH", List.of()));
                continue;
            }
            Map<F, String> fields = new EnumMap<>(type);
            for (int index = 0; index < columns.size(); index++) {
                F column = columns.get(index);
                if (column != null) fields.put(column, clean(row.cells().get(index)));
            }
            records.add(new MappedRow<>(row.line(), fields));
        }
        if (csv.size() == 1 && reviews.isEmpty()) {
            reviews.add(new Review(header.line(), "NO_DATA_ROWS", List.of()));
        }
        return records;
    }

    enum Dataset {
        CURRICULUM, CATALOG, CLASSES
    }

    private record PlanCourseKey(int gradeYear, String major, String version, String courseCode) {
    }

    private record MappedRow<F>(int line, Map<F, String> fields) {
    }

    record Review(Integer line, String reason, List<String> fields) {
    }

    record Preview(List<?> records, List<Review> reviews) {
    }
}

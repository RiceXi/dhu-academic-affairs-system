package com.dhu.courseselection.importer;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class CurriculumRows {
    private CurriculumRows() {
    }

    enum Field {
        GRADE_YEAR("gradeYear"), MAJOR("major"), PLAN_VERSION("planVersion"),
        COURSE_CODE("courseCode"), COURSE_NAME("courseName"), CREDITS("credits"),
        SUGGESTED_TERM("suggestedTerm"), CATEGORY("category"), COURSE_NATURE("courseNature"),
        TOTAL_HOURS("totalHours"), IN_CLASS_HOURS("inClassHours"), OUT_CLASS_HOURS("outClassHours"),
        COMPUTER_HOURS("computerHours"), LAB_HOURS("labHours");

        final String key;

        Field(String key) {
            this.key = key;
        }

        static Field fromHeader(String text) {
            return switch (clean(text).replaceAll("\\s+", "").toLowerCase(Locale.ROOT)) {
                case "年级", "入学年级", "gradeyear" -> GRADE_YEAR;
                case "专业", "专业名称", "major" -> MAJOR;
                case "方案版本", "培养方案版本", "planversion" -> PLAN_VERSION;
                case "课程编号", "课程代码", "coursecode" -> COURSE_CODE;
                case "课程名称", "coursename" -> COURSE_NAME;
                case "学分", "credits" -> CREDITS;
                case "建议学习学期", "建议学期", "修读学期", "suggestedterm" -> SUGGESTED_TERM;
                case "类别", "课程类别", "category" -> CATEGORY;
                case "课程性质", "coursenature" -> COURSE_NATURE;
                case "总学时", "学时共计", "课程学时-共计", "totalhours" -> TOTAL_HOURS;
                case "课内学时", "课程学时-课内", "inclasshours" -> IN_CLASS_HOURS;
                case "课外学时", "课程学时-课外", "outclasshours" -> OUT_CLASS_HOURS;
                case "上机学时", "课程学时-上机", "computerhours" -> COMPUTER_HOURS;
                case "实验学时", "课程学时-实验", "labhours" -> LAB_HOURS;
                default -> null;
            };
        }
    }

    static boolean isCourseHeader(List<Field> fields) {
        return List.of(Field.COURSE_CODE, Field.COURSE_NAME, Field.CREDITS).stream()
                .filter(fields::contains).count() >= 2;
    }

    static String clean(String input) {
        return input == null ? "" : Normalizer.normalize(input, Normalizer.Form.NFKC)
                .replaceAll("[\\p{Z}\\s]+", " ").strip();
    }

    static boolean termCode(String input) {
        return input.matches("[1-4][AB]");
    }

    static boolean courseCode(String input) {
        return input.matches("[A-Z0-9][A-Z0-9._-]{0,63}");
    }

    static boolean damagedText(String text) {
        return text.codePoints().anyMatch(code -> code == 0xfffd || Character.getType(code) == Character.PRIVATE_USE);
    }

    record Context(String gradeYear, String major, String planVersion) {
        Context {
            gradeYear = clean(gradeYear);
            major = clean(major);
            planVersion = clean(planVersion);
        }
    }

    record Location(Integer page, Integer table, Integer row) {
    }

    record Candidate(Location location, Map<Field, String> values) {
    }

    record ReviewItem(Location sourceLocation, String reason, List<String> fields) {
    }

    record Parsed(List<Candidate> candidates, List<ReviewItem> reviewItems, List<String> attachmentUrls) {
        Parsed(List<Candidate> candidates, List<ReviewItem> reviewItems) {
            this(candidates, reviewItems, List.of());
        }
    }

    record Course(
            int gradeYear, String major, String planVersion, String courseCode, String courseName, BigDecimal credits,
            String suggestedTerm, String category, String courseNature, Location sourceLocation, Hours hours
    ) {
    }

    record Hours(Integer total, Integer inClass, Integer outClass, Integer computer, Integer lab) {
    }

    record Validated(List<Course> courses, List<ReviewItem> reviewItems) {
    }

    static Validated validate(Parsed parsed, Context defaults) {
        List<Course> courses = new ArrayList<>();
        List<ReviewItem> reviewItems = new ArrayList<>(parsed.reviewItems());
        for (var candidate : parsed.candidates()) {
            Map<Field, String> values = candidate.values();
            String gradeYear = value(values, Field.GRADE_YEAR, defaults.gradeYear()).replaceFirst("级$", "");
            String major = value(values, Field.MAJOR, defaults.major());
            String version = value(values, Field.PLAN_VERSION, defaults.planVersion());
            String code = value(values, Field.COURSE_CODE, "").toUpperCase(Locale.ROOT);
            String name = value(values, Field.COURSE_NAME, "");
            String credits = value(values, Field.CREDITS, "");
            String term = value(values, Field.SUGGESTED_TERM, "").toUpperCase(Locale.ROOT);
            String category = value(values, Field.CATEGORY, "");
            String courseNature = value(values, Field.COURSE_NATURE, "");
            List<String> invalid = new ArrayList<>();
            if (!gradeYear.matches("(19|[2-9][0-9])[0-9]{2}")) invalid.add(Field.GRADE_YEAR.key);
            if (major.isEmpty() || damagedText(major)) invalid.add(Field.MAJOR.key);
            if (version.isEmpty() || damagedText(version)) invalid.add(Field.PLAN_VERSION.key);
            if (!courseCode(code)) invalid.add(Field.COURSE_CODE.key);
            if (name.isEmpty() || damagedText(name)) invalid.add(Field.COURSE_NAME.key);
            if (!credits.matches("[0-9]{1,4}(\\.[0-9]{1,3})?")) invalid.add(Field.CREDITS.key);
            if (!termCode(term)) invalid.add(Field.SUGGESTED_TERM.key);
            if (damagedText(category)) invalid.add(Field.CATEGORY.key);
            if (damagedText(courseNature)) invalid.add(Field.COURSE_NATURE.key);
            var hours = new Hours(hours(values, Field.TOTAL_HOURS, invalid), hours(values, Field.IN_CLASS_HOURS, invalid),
                    hours(values, Field.OUT_CLASS_HOURS, invalid), hours(values, Field.COMPUTER_HOURS, invalid),
                    hours(values, Field.LAB_HOURS, invalid));

            if (invalid.isEmpty()) {
                courses.add(new Course(Integer.parseInt(gradeYear), major, version, code, name,
                        new BigDecimal(credits), term, category, courseNature, candidate.location(), hours));
            } else {
                reviewItems.add(new ReviewItem(candidate.location(), "MISSING_OR_INVALID_FIELDS", invalid));
            }
        }
        if (parsed.candidates().isEmpty() && reviewItems.isEmpty()) {
            reviewItems.add(new ReviewItem(new Location(null, null, null), "NO_COURSE_ROWS", List.of()));
        }
        return new Validated(courses, reviewItems);
    }

    private static Integer hours(Map<Field, String> values, Field field, List<String> invalid) {
        String raw = value(values, field, "");
        if (raw.isEmpty()) return null;
        if (raw.matches("[0-9]{1,5}")) {
            int hours = Integer.parseInt(raw);
            if (hours <= Short.MAX_VALUE) return hours;
        }
        invalid.add(field.key);
        return null;
    }

    private static String value(Map<Field, String> values, Field field, String fallback) {
        String present = clean(values.get(field));
        return present.isEmpty() ? fallback : present;
    }
}

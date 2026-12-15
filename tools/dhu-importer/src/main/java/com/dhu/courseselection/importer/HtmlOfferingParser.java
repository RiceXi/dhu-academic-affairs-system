package com.dhu.courseselection.importer;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static com.dhu.courseselection.importer.CurriculumRows.clean;
import static com.dhu.courseselection.importer.CurriculumRows.courseCode;

final class HtmlOfferingParser {
    private static final Pattern COUNTS = Pattern.compile("([0-9]{1,9}) */ *([0-9]{1,9}) */ *([0-9]{1,9})");
    private static final String WEEK_RANGE = "[0-9]{1,2}(?:[-–][0-9]{1,2})?";
    private static final Pattern WEEK_RANGE_PATTERN = Pattern.compile("([0-9]{1,2})(?:[-–]([0-9]{1,2}))?");
    private static final Pattern WEEKS = Pattern.compile(
            "(?<ranges>" + WEEK_RANGE + "(?:[,、]" + WEEK_RANGE + ")*)"
                    + "(?:周(?:\\((?<parenthesizedParity>[单双])周?\\))?|(?<directParity>[单双])周)"
    );
    private static final Pattern NAMED_WEEK = Pattern.compile("第([0-9]{1,2})周");
    private static final Pattern PERIODS = Pattern.compile("[0-9]{1,2}(?:\\.[0-9]{1,2})*节?");
    private static final Pattern TIME = Pattern.compile(
            "((?:周|星期)[一二三四五六日天])(?:[. ]+)([0-9]{1,2}(?:\\.[0-9]{1,2})*节?)"
    );

    Result parse(byte[] input, String term) throws IOException {
        var html = Jsoup.parse(new ByteArrayInputStream(input), null, "");
        List<Course> catalog = new ArrayList<>();
        List<TeachingClass> classes = new ArrayList<>();
        List<Review> reviews = new ArrayList<>();
        Set<String> seenCourses = new HashSet<>();
        Set<String> seenClasses = new HashSet<>();
        Set<Dataset> observed = EnumSet.noneOf(Dataset.class);
        var tables = html.select("table");
        for (int index = 0; index < tables.size(); index++) {
            readTable(tables.get(index), index + 1, term, catalog, classes, reviews, seenCourses, seenClasses,
                    observed);
        }
        if (observed.isEmpty() && reviews.isEmpty()) {
            reviews.add(new Review(null, "NO_OFFERING_TABLE", List.of()));
        }
        return new Result(List.copyOf(catalog), List.copyOf(classes), List.copyOf(reviews), List.copyOf(observed));
    }

    private void readTable(
            Element table, int tableNumber, String term, List<Course> catalog, List<TeachingClass> classes,
            List<Review> reviews, Set<String> seenCourses, Set<String> seenClasses, Set<Dataset> observed
    ) {
        var rows = table.select("tr").stream().filter(row -> row.closest("table") == table).toList();
        List<Column> columns = List.of();
        for (int index = 0; index < rows.size(); index++) {
            var cells = rows.get(index).children().stream()
                    .filter(cell -> cell.tagName().equals("td") || cell.tagName().equals("th")).toList();
            var headings = cells.stream().map(cell -> Column.header(cell.text())).toList();
            boolean header = headings.contains(Column.COURSE_NAME)
                    && (headings.contains(Column.COURSE_CODE) || headings.contains(Column.SELECTION_NO)
                    || headings.contains(Column.CLASS_NO));
            if (header) {
                columns = headings;
                if (hasRequiredColumns(headings)) {
                    observed.add(isClassTable(headings) ? Dataset.CLASSES : Dataset.CATALOG);
                } else {
                    reviews.add(new Review(new Location(tableNumber, index + 1), "INCOMPLETE_HEADER", List.of()));
                }
                if (cells.stream().anyMatch(this::hasMergedCell)) {
                    reviews.add(new Review(new Location(tableNumber, index + 1), "UNSUPPORTED_MERGED_CELLS", List.of()));
                    return;
                }
                continue;
            }
            if (columns.isEmpty() || cells.stream().noneMatch(cell -> cell.tagName().equals("td"))
                    || cells.stream().allMatch(cell -> clean(cell.text()).isEmpty())) continue;

            var location = new Location(tableNumber, index + 1);
            List<Meeting> nestedMeetings = null;
            int fieldCount = cells.size();
            if (hasNestedSchedule(columns, cells)) {
                nestedMeetings = readNestedSchedule(cells.getLast());
                if (nestedMeetings == null) {
                    reviews.add(invalid(location, List.of("nestedMeetings")));
                    continue;
                }
                fieldCount--;
            } else if (cells.stream().anyMatch(this::hasMergedCell)) {
                reviews.add(new Review(location, "UNSUPPORTED_MERGED_CELLS", List.of()));
                continue;
            } else if (cells.size() != columns.size()) {
                reviews.add(new Review(location, "COLUMN_COUNT_MISMATCH", List.of()));
                continue;
            }
            Map<Column, String> values = new EnumMap<>(Column.class);
            boolean conflictingColumns = false;
            for (int cell = 0; cell < fieldCount; cell++) {
                Column column = columns.get(cell);
                String value = clean(cells.get(cell).text());
                if (column == null || value.isEmpty()) continue;
                String previous = values.putIfAbsent(column, value);
                if (previous != null && !previous.equals(value) && column != Column.ADDITIONAL_MEETING) {
                    conflictingColumns = true;
                }
            }
            if (conflictingColumns) {
                reviews.add(new Review(location, "CONFLICTING_COLUMNS", List.of()));
                continue;
            }
            if (isClassTable(columns)) {
                readClass(values, nestedMeetings, location, term, classes, reviews, seenClasses);
            } else {
                readCourse(values, location, term, catalog, reviews, seenCourses);
            }
        }
    }

    private boolean hasMergedCell(Element cell) {
        return cell.hasAttr("colspan") && !cell.attr("colspan").equals("1")
                || cell.hasAttr("rowspan") && !cell.attr("rowspan").equals("1");
    }

    private boolean hasNestedSchedule(List<Column> columns, List<Element> cells) {
        if (!isClassTable(columns) || cells.isEmpty() || cells.size() != columns.size() - 2
                || !columns.subList(columns.size() - 3, columns.size())
                .equals(List.of(Column.WEEKS, Column.TIME, Column.ROOM))) return false;
        return cells.getLast().attr("colspan").equals("3") && !cells.getLast().hasAttr("rowspan")
                && cells.subList(0, cells.size() - 1).stream().noneMatch(this::hasMergedCell)
                && cells.getLast().select("table").size() == 1;
    }

    private List<Meeting> readNestedSchedule(Element cell) {
        List<Meeting> meetings = new ArrayList<>();
        for (Element row : cell.selectFirst("table").select("tr")) {
            var cells = row.children();
            if (cells.size() != 3 || cells.stream().anyMatch(this::hasMergedCell)) return null;
            String weeksText = clean(cells.get(0).text());
            String timeText = clean(cells.get(1).text());
            String room = clean(cells.get(2).text());
            if (weeksText.isEmpty() && timeText.isEmpty() && room.isEmpty()) continue;
            var ranges = weeks(weeksText);
            var schedule = schedule(Map.of(Column.TIME, timeText));
            if (ranges.isEmpty() || schedule == null) return null;
            for (Weeks range : ranges) {
                var meeting = new Meeting(range, schedule, room);
                if (meetings.contains(meeting)) continue;
                if (meetings.stream().anyMatch(meeting::overlaps)) return null;
                meetings.add(meeting);
            }
        }
        return List.copyOf(meetings);
    }

    static boolean isClassTable(List<Column> columns) {
        return columns.contains(Column.SELECTION_NO) || columns.contains(Column.CLASS_NO);
    }

    static boolean hasRequiredColumns(List<Column> columns) {
        if (!columns.contains(Column.COURSE_CODE) || !columns.contains(Column.COURSE_NAME)) return false;
        if (!isClassTable(columns)) {
            return columns.contains(Column.CREDITS) && columns.contains(Column.DEPARTMENT);
        }
        return columns.contains(Column.WEEKS) && columns.contains(Column.ROOM)
                && (columns.contains(Column.COUNTS) || columns.contains(Column.CAPACITY))
                && (columns.contains(Column.TIME) || (columns.contains(Column.DAY) && columns.contains(Column.PERIODS)));
    }

    Result validateRows(List<InputRow> rows, String term, Dataset dataset) {
        List<Course> catalog = new ArrayList<>();
        List<TeachingClass> classes = new ArrayList<>();
        List<Review> reviews = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (var row : rows) {
            if (dataset == Dataset.CATALOG) {
                readCourse(row.fields(), row.location(), term, catalog, reviews, seen);
            } else {
                readClass(row.fields(), null, row.location(), term, classes, reviews, seen);
            }
        }
        return new Result(List.copyOf(catalog), List.copyOf(classes), List.copyOf(reviews), List.of(dataset));
    }

    private void readCourse(Map<Column, String> fields, Location location, String term, List<Course> catalog,
                            List<Review> reviews, Set<String> seenCourses) {
        List<String> invalid = baseErrors(fields, term);
        BigDecimal credits = credits(fields);
        if (credits == null) invalid.add("credits");
        if (value(fields, Column.DEPARTMENT).isEmpty()) invalid.add("department");
        if (!invalid.isEmpty()) {
            reviews.add(invalid(location, invalid));
            return;
        }
        if (!seenCourses.add(code(fields))) {
            reviews.add(new Review(location, "DUPLICATE_COURSE", List.of("courseCode")));
            return;
        }
        catalog.add(new Course(code(fields), value(fields, Column.COURSE_NAME), credits,
                value(fields, Column.DEPARTMENT), location));
    }

    private void readClass(Map<Column, String> fields, List<Meeting> nested, Location location, String term,
                           List<TeachingClass> classes, List<Review> reviews, Set<String> seenClasses) {
        List<String> invalid = baseErrors(fields, term);
        String selectionNo = value(fields, Column.SELECTION_NO);
        String classNo = value(fields, Column.CLASS_NO);
        if ((selectionNo.isEmpty() && classNo.isEmpty()) || (!selectionNo.isEmpty() && !validIdentifier(selectionNo))
                || (!classNo.isEmpty() && !validIdentifier(classNo))) {
            invalid.add("selectionNoOrClassNo");
        }
        var counts = counts(fields);
        if (counts == null || counts.enrolled() != null && counts.enrolled() > counts.capacity()) {
            invalid.add("capacityCounts");
        }
        var meetings = nested == null ? flatMeetings(fields, invalid) : nested;
        var meeting = meetings.isEmpty() ? null : meetings.getFirst();
        if (!value(fields, Column.ADDITIONAL_MEETING).isEmpty()) invalid.add("additionalMeeting");
        String teacherCode = value(fields, Column.TEACHER_CODE);
        if (!teacherCode.isEmpty() && !validIdentifier(teacherCode)) invalid.add("teacherCode");
        BigDecimal credits = credits(fields);
        if (credits == null && !value(fields, Column.CREDITS).isEmpty()) invalid.add("credits");
        if (!invalid.isEmpty()) {
            reviews.add(invalid(location, invalid));
            return;
        }
        var section = new TeachingClass(code(fields), value(fields, Column.COURSE_NAME), selectionNo, classNo, credits,
                value(fields, Column.DEPARTMENT), value(fields, Column.MAJOR), value(fields, Column.COURSE_NATURE),
                counts, meeting == null ? null : meeting.weeks(), meeting == null ? null : meeting.schedule(),
                meeting == null ? "" : meeting.room(), teacherCode, value(fields, Column.MAJOR_PRIORITY), location,
                meetings.isEmpty() ? List.of() : meetings.subList(1, meetings.size()));
        if (!seenClasses.add(section.preferredKey())) {
            reviews.add(new Review(location, "DUPLICATE_CLASS", List.of("selectionNoOrClassNo")));
            return;
        }
        classes.add(section);
    }

    private List<Meeting> flatMeetings(Map<Column, String> fields, List<String> invalid) {
        String room = value(fields, Column.ROOM);
        if (List.of(Column.WEEKS, Column.TIME, Column.DAY, Column.PERIODS, Column.ROOM)
                .stream().allMatch(field -> value(fields, field).isEmpty())) return List.of();
        var ranges = weeks(value(fields, Column.WEEKS));
        var schedule = schedule(fields);
        if (ranges.isEmpty()) invalid.add("weeks");
        if (schedule == null) {
            invalid.add("schedule");
            return List.of();
        }
        return ranges.stream().map(range -> new Meeting(range, schedule, room)).toList();
    }

    private List<String> baseErrors(Map<Column, String> fields, String term) {
        List<String> invalid = new ArrayList<>();
        if (!courseCode(code(fields))) invalid.add("courseCode");
        if (value(fields, Column.COURSE_NAME).isEmpty()) invalid.add("courseName");
        String rowTerm = value(fields, Column.TERM);
        if (!rowTerm.isEmpty() && !rowTerm.equalsIgnoreCase(term)) invalid.add("term");
        return invalid;
    }

    private String code(Map<Column, String> fields) {
        return value(fields, Column.COURSE_CODE).toUpperCase(Locale.ROOT);
    }

    private BigDecimal credits(Map<Column, String> fields) {
        String value = value(fields, Column.CREDITS);
        return value.matches("[0-9]{1,4}(\\.[0-9]{1,3})?") ? new BigDecimal(value) : null;
    }

    private Review invalid(Location location, List<String> fields) {
        return new Review(location, "MISSING_OR_INVALID_FIELDS", List.copyOf(fields));
    }

    private boolean validIdentifier(String value) {
        return value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    }

    private Counts counts(Map<Column, String> fields) {
        String combined = value(fields, Column.COUNTS);
        var matcher = COUNTS.matcher(combined);
        Integer capacity = count(fields, Column.CAPACITY);
        Integer applied = count(fields, Column.APPLIED);
        Integer enrolled = count(fields, Column.ENROLLED);
        if (malformed(fields, Column.CAPACITY, capacity) || malformed(fields, Column.APPLIED, applied)
                || malformed(fields, Column.ENROLLED, enrolled)) return null;
        if (combined.isEmpty()) {
            return capacity == null ? null : new Counts(capacity, applied, enrolled);
        }
        if (!matcher.matches()) return null;
        int maximum = Integer.parseInt(matcher.group(1));
        int applications = Integer.parseInt(matcher.group(2));
        int enrollments = Integer.parseInt(matcher.group(3));
        if (capacity != null && capacity != maximum || applied != null && applied != applications
                || enrolled != null && enrolled != enrollments) return null;
        return new Counts(maximum, applications, enrollments);
    }

    private Integer count(Map<Column, String> fields, Column field) {
        String number = value(fields, field);
        return number.matches("[0-9]{1,9}") ? Integer.valueOf(number) : null;
    }

    private boolean malformed(Map<Column, String> fields, Column field, Integer parsed) {
        return parsed == null && !value(fields, field).isEmpty();
    }

    private List<Weeks> weeks(String value) {
        String compact = value.replace(" ", "");
        var namedWeek = NAMED_WEEK.matcher(compact);
        var matcher = WEEKS.matcher(namedWeek.matches() ? namedWeek.group(1) + "周" : compact);
        if (!matcher.matches()) return List.of();
        String parenthesizedParity = matcher.group("parenthesizedParity");
        String parity = parenthesizedParity == null ? matcher.group("directParity") : parenthesizedParity;
        String pattern = switch (parity) {
            case null -> "ALL";
            case "单" -> "ODD";
            default -> "EVEN";
        };

        List<Weeks> ranges = new ArrayList<>();
        for (String valueRange : matcher.group("ranges").split("[,、]")) {
            var range = WEEK_RANGE_PATTERN.matcher(valueRange);
            if (!range.matches()) return List.of();
            int first = Integer.parseInt(range.group(1));
            int last = range.group(2) == null ? first : Integer.parseInt(range.group(2));
            if (first < 1 || last < first || last > 53) return List.of();
            var weeks = new Weeks(first, last, pattern);
            if (first == last && !weeks.includes(first) || ranges.stream().anyMatch(weeks::overlaps)) {
                return List.of();
            }
            ranges.add(weeks);
        }
        return List.copyOf(ranges);
    }

    private Schedule schedule(Map<Column, String> fields) {
        String combined = value(fields, Column.TIME);
        String day = value(fields, Column.DAY);
        String periods = value(fields, Column.PERIODS);
        if (!combined.isEmpty()) {
            var matcher = TIME.matcher(combined);
            if (!matcher.matches()) return null;
            Schedule parsed = schedule(matcher.group(1), matcher.group(2));
            if (parsed == null || (!day.isEmpty() && day(day) != parsed.dayOfWeek())
                    || (!periods.isEmpty() && !parsed.periods().equals(periods(periods)))) return null;
            return parsed;
        }
        return schedule(day, periods);
    }

    private Schedule schedule(String day, String value) {
        int dayOfWeek = day(day);
        List<Integer> periods = periods(value);
        return dayOfWeek == 0 || periods.isEmpty() ? null : new Schedule(dayOfWeek, periods);
    }

    private int day(String day) {
        return switch (day.replaceFirst("^(星期|周)", "")) {
            case "一", "1" -> 1;
            case "二", "2" -> 2;
            case "三", "3" -> 3;
            case "四", "4" -> 4;
            case "五", "5" -> 5;
            case "六", "6" -> 6;
            case "日", "天", "7" -> 7;
            default -> 0;
        };
    }

    private List<Integer> periods(String value) {
        if (!PERIODS.matcher(value).matches()) return List.of();
        Set<Integer> periods = new HashSet<>();
        for (String item : value.replaceFirst("节$", "").split("\\.")) {
            int period = Integer.parseInt(item);
            if (period < 1 || !periods.add(period)) return List.of();
        }
        return periods.stream().sorted().toList();
    }

    private String value(Map<Column, String> fields, Column field) {
        return fields.getOrDefault(field, "");
    }

    enum Column {
        TERM, COURSE_CODE, COURSE_NAME, CREDITS, DEPARTMENT, MAJOR, COURSE_NATURE, SELECTION_NO, CLASS_NO,
        COUNTS, CAPACITY, APPLIED, ENROLLED, WEEKS, TIME, DAY, PERIODS, ROOM, TEACHER_CODE, MAJOR_PRIORITY,
        ADDITIONAL_MEETING;

        static Column csvHeader(String title) {
            Column alias = header(title);
            if (alias != null) return alias;
            String key = clean(title).replace("_", "").toLowerCase(Locale.ROOT);
            if (key.equals("dayofweek")) return DAY;
            return java.util.Arrays.stream(values())
                    .filter(column -> column.name().replace("_", "").toLowerCase(Locale.ROOT).equals(key))
                    .findFirst().orElse(null);
        }

        static Column header(String title) {
            return switch (clean(title).replace(" ", "")) {
                case "学期", "学年学期" -> TERM;
                case "课程编号", "课程代码" -> COURSE_CODE;
                case "课程名称" -> COURSE_NAME;
                case "学分" -> CREDITS;
                case "学院", "开课学院", "开课院系" -> DEPARTMENT;
                case "专业", "专业名称" -> MAJOR;
                case "课程性质" -> COURSE_NATURE;
                case "选课序号" -> SELECTION_NO;
                case "教学班序号", "教学班号", "班级序号" -> CLASS_NO;
                case "最大/申请/已录" -> COUNTS;
                case "最大人数", "容量", "允许最大人数" -> CAPACITY;
                case "申请人数" -> APPLIED;
                case "已录人数", "录取人数", "已选人数" -> ENROLLED;
                case "上课周次", "上课周次1", "周次", "周次1" -> WEEKS;
                case "上课时间", "上课时间1" -> TIME;
                case "星期", "上课星期" -> DAY;
                case "节次", "上课节次" -> PERIODS;
                case "上课地点", "上课地点1", "地点", "教室" -> ROOM;
                case "上课时间2", "上课时间3", "上课周次2", "上课周次3", "周次2", "周次3",
                        "上课地点2", "上课地点3" -> ADDITIONAL_MEETING;
                case "教师代号" -> TEACHER_CODE;
                case "优选专业", "建议优选专业", "专业优先说明" -> MAJOR_PRIORITY;
                default -> null;
            };
        }
    }

    record Location(Integer table, int row) {
    }

    record InputRow(Location location, Map<Column, String> fields) {
    }

    record Course(String courseCode, String courseName, BigDecimal credits, String department,
                  Location sourceLocation) {
    }

    record Counts(int capacity, Integer applied, Integer enrolled) {
    }

    record Weeks(int first, int last, String pattern) {
        boolean includes(int week) {
            return week >= first && week <= last && (pattern.equals("ALL")
                    || week % 2 == (pattern.equals("ODD") ? 1 : 0));
        }

        boolean overlaps(Weeks other) {
            return IntStream.rangeClosed(Math.max(first, other.first), Math.min(last, other.last))
                    .anyMatch(week -> includes(week) && other.includes(week));
        }
    }

    record Schedule(int dayOfWeek, List<Integer> periods) {
    }

    record Meeting(Weeks weeks, Schedule schedule, String room) {
        boolean overlaps(Meeting other) {
            return room.equals(other.room) && schedule.dayOfWeek == other.schedule.dayOfWeek
                    && weeks.overlaps(other.weeks)
                    && schedule.periods.stream().anyMatch(other.schedule.periods::contains);
        }
    }

    record TeachingClass(String courseCode, String courseName, String selectionNo, String classNo, BigDecimal credits,
                         String department, String major, String courseNature, Counts counts, Weeks weeks,
                         Schedule schedule, String room, String teacherCode, String majorPriority,
                         Location sourceLocation, List<Meeting> additionalMeetings) {
        TeachingClass {
            additionalMeetings = additionalMeetings == null ? List.of() : List.copyOf(additionalMeetings);
        }

        String preferredKey() {
            return selectionNo.isEmpty() ? classNumberKey() : "selection/" + selectionNo;
        }

        String classNumberKey() {
            return "class/" + courseCode + "/" + classNo;
        }
    }

    record Review(Location sourceLocation, String reason, List<String> fields) {
    }

    enum Dataset {
        CATALOG, CLASSES
    }

    record Result(List<Course> catalog, List<TeachingClass> classes, List<Review> reviewItems,
                  List<Dataset> observedTables) {
        Result {
            observedTables = observedTables == null ? List.of() : List.copyOf(observedTables);
        }
    }
}

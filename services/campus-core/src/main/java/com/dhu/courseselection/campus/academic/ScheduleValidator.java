package com.dhu.courseselection.campus.academic;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.dhu.courseselection.campus.academic.Scheduling.*;
import static com.dhu.courseselection.campus.academic.SchedulingStore.Section;
import static com.dhu.courseselection.campus.academic.SchedulingStore.Term;

final class ScheduleValidator {
    private final Term term;
    private final Plan plan;
    private final Map<Long, Section> sections;
    private final Map<String, Long> groupIds;
    private final Set<String> activeTeachers;
    private final Set<Conflict> conflicts = new LinkedHashSet<>();
    private final Set<LocalDate> closedDates = new HashSet<>();
    private final Map<Integer, Period> periods = new LinkedHashMap<>();
    private final Map<String, Room> rooms = new HashMap<>();
    private final Set<Slot> unavailable = new HashSet<>();
    private final Map<Slot, Long> occupied = new HashMap<>();
    private final Map<DailyResource, List<Entry>> timelines = new LinkedHashMap<>();
    private final List<Entry> entries = new ArrayList<>();
    private final Map<Long, List<Long>> groupsByClass = new LinkedHashMap<>();

    ScheduleValidator(Term term, Plan plan, Map<Long, Section> sections, Map<String, Long> groupIds,
                      List<String> activeTeachers) {
        this.term = term;
        this.plan = plan;
        this.sections = sections;
        this.groupIds = groupIds;
        this.activeTeachers = Set.copyOf(activeTeachers);
    }

    Analysis run() {
        boolean calendarValid = calendar();
        boolean periodsValid = periods();
        rooms();
        unavailable();
        if (sections.isEmpty()) report(Problem.NO_TEACHING_CLASSES, null, null, null, null, null);
        var planned = new HashSet<Long>();
        for (ClassPlan item : plan.classes()) {
            Long id = item.teachingClassId();
            if (!planned.add(id)) {
                report(Problem.DUPLICATE_CLASS, id, null, null, null, null);
                continue;
            }
            Section section = sections.get(id);
            if (section == null) {
                report(Problem.UNKNOWN_CLASS, id, null, null, null, null);
                continue;
            }
            classPlan(item, section, calendarValid && periodsValid);
        }
        sections.keySet().stream().filter(id -> !planned.contains(id))
                .forEach(id -> report(Problem.UNSCHEDULED_CLASS, id, null, null, null, null));
        checkTravel();
        return new Analysis(List.copyOf(entries), List.copyOf(conflicts), groupsByClass);
    }

    private boolean calendar() {
        Calendar calendar = plan.calendar();
        LocalDate monday = term.starts().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        long weeks = ChronoUnit.WEEKS.between(monday, term.ends()) + 1;
        boolean valid = monday.equals(calendar.firstMonday()) && calendar.weeks() == weeks;
        if (!valid) report(Problem.INVALID_CALENDAR, null, null, null, null, null);
        for (LocalDate date : calendar.closedDates()) {
            if (!inTerm(date)) {
                report(Problem.INVALID_CALENDAR, null, null, date, null, null);
                valid = false;
            } else if (!closedDates.add(date)) {
                report(Problem.DUPLICATE_DATE, null, null, date, null, null);
                valid = false;
            }
        }
        return valid;
    }

    private boolean periods() {
        Period previous = null;
        boolean valid = true;
        var sorted = plan.periods().stream().sorted(Comparator.comparing(Period::number)).toList();
        for (Period period : sorted) {
            if (periods.putIfAbsent(period.number(), period) != null) {
                report(Problem.DUPLICATE_PERIOD, null, null, null, period.number(), null);
                valid = false;
                continue;
            }
            if (!period.startsAt().isBefore(period.endsAt()) || period.startsAt().getNano() != 0
                    || period.endsAt().getNano() != 0) {
                report(Problem.INVALID_PERIOD, null, null, null, period.number(), null);
                valid = false;
            }
            if (previous != null && period.startsAt().isBefore(previous.endsAt())) {
                report(Problem.OVERLAPPING_PERIODS, null, null, null, period.number(), null);
                valid = false;
            }
            previous = period;
        }
        return valid;
    }

    private void rooms() {
        for (Room room : plan.rooms()) {
            String code = code(room.code());
            if (code.length() > 100) {
                report(Problem.INVALID_ROOM, null, null, null, null, code);
            } else if (rooms.putIfAbsent(code, room) != null) {
                report(Problem.DUPLICATE_ROOM, null, null, null, null, code);
            }
        }
    }

    private void unavailable() {
        for (Unavailable slot : plan.unavailable()) {
            String code = code(slot.resourceCode());
            boolean known = slot.kind() == ResourceKind.ROOM ? rooms.containsKey(code) : activeTeachers.contains(code);
            if (!known || !inTerm(slot.date())) {
                report(Problem.INVALID_UNAVAILABLE, null, null, slot.date(), null, code);
                continue;
            }
            Kind kind = slot.kind() == ResourceKind.ROOM ? Kind.ROOM : Kind.TEACHER;
            for (int period : slot.periods()) {
                if (!periods.containsKey(period)) {
                    report(Problem.INVALID_UNAVAILABLE, null, null, slot.date(), period, code);
                } else {
                    unavailable.add(new Slot(new Resource(kind, code), slot.date(), period));
                }
            }
        }
    }

    private void classPlan(ClassPlan item, Section section, boolean couldSchedule) {
        long id = section.id();
        if (item.meetings().isEmpty()) {
            report(Problem.UNSCHEDULED_CLASS, id, null, null, null, null);
        }
        if (section.teachers().isEmpty()) {
            report(Problem.MISSING_TEACHER, id, null, null, null, null);
        }
        List<Resource> resources = new ArrayList<>();
        resources.add(new Resource(Kind.CLASS, Long.toString(id)));
        for (var teacher : section.teachers()) {
            if (!teacher.active()) {
                report(Problem.INACTIVE_TEACHER, id, null, null, null, teacher.code());
            }
            resources.add(new Resource(Kind.TEACHER, teacher.code()));
        }
        var groups = new LinkedHashSet<Long>();
        for (String value : item.classGroupCodes()) {
            String group = code(value);
            Long groupId = groupIds.get(group);
            if (groupId == null) {
                report(Problem.UNKNOWN_GROUP, id, null, null, null, group);
            } else if (groups.add(groupId)) {
                resources.add(new Resource(Kind.GROUP, group));
            }
        }
        groupsByClass.put(id, List.copyOf(groups));
        if (couldSchedule) {
            for (Meeting meeting : item.meetings()) {
                meeting(item, section, meeting, resources);
            }
        }
    }

    private void meeting(ClassPlan item, Section section, Meeting meeting, List<Resource> resources) {
        long id = section.id();
        String roomCode = code(meeting.roomCode());
        Room room = rooms.get(roomCode);
        if (room == null) {
            report(Problem.UNKNOWN_ROOM, id, null, null, null, roomCode);
            return;
        }
        if (room.capacity() < section.capacity()) {
            report(Problem.ROOM_CAPACITY, id, null, null, null, roomCode);
        }
        if (item.requiredRoomType() != null && !item.requiredRoomType().equalsIgnoreCase(room.type())) {
            report(Problem.ROOM_TYPE, id, null, null, null, roomCode);
        }
        if (meeting.firstWeek() > meeting.lastWeek() || meeting.lastWeek() > plan.calendar().weeks()) {
            report(Problem.INVALID_WEEKS, id, null, null, null, null);
            return;
        }
        var requested = meeting.periods().stream().distinct().sorted().toList();
        if (requested.size() != meeting.periods().size()) {
            report(Problem.DUPLICATE_PERIOD, id, null, null, null, null);
            return;
        }
        var unknown = requested.stream().filter(period -> !periods.containsKey(period)).toList();
        if (!unknown.isEmpty()) {
            unknown.forEach(period -> report(Problem.UNKNOWN_PERIOD, id, null, null, period, null));
            return;
        }
        List<Resource> used = new ArrayList<>(resources);
        used.add(new Resource(Kind.ROOM, roomCode));
        var ranges = ranges(requested);
        boolean scheduled = false;
        for (int week = meeting.firstWeek(); week <= meeting.lastWeek(); week++) {
            if (meeting.weekPattern() == WeekPattern.ODD && week % 2 == 0
                    || meeting.weekPattern() == WeekPattern.EVEN && week % 2 != 0) continue;
            LocalDate date = plan.calendar().firstMonday().plusWeeks(week - 1L).plusDays(meeting.dayOfWeek() - 1L);
            if (!inTerm(date) || closedDates.contains(date)) continue;
            scheduled = true;
            for (Range range : ranges) {
                reserve(used, new Entry(id, week, date, range.first(), range.last(),
                        periods.get(range.first()).startsAt(), periods.get(range.last()).endsAt(),
                        roomCode, code(room.campusCode())));
            }
        }
        if (!scheduled) report(Problem.NO_TEACHING_DATES, id, null, null, null, null);
    }

    private List<Range> ranges(List<Integer> requested) {
        List<Range> ranges = new ArrayList<>();
        int first = requested.getFirst();
        int last = first;
        for (int period : requested.subList(1, requested.size())) {
            if (period != last + 1) {
                ranges.add(new Range(first, last));
                first = period;
            }
            last = period;
        }
        ranges.add(new Range(first, last));
        return ranges;
    }

    private void reserve(List<Resource> resources, Entry entry) {
        entries.add(entry);
        for (Resource resource : resources) {
            if (plan.campusTransferMinutes() > 0 && (resource.kind() == Kind.GROUP || resource.kind() == Kind.TEACHER)) {
                timelines.computeIfAbsent(new DailyResource(resource, entry.date()), key -> new ArrayList<>()).add(entry);
            }
            for (int period = entry.firstPeriod(); period <= entry.lastPeriod(); period++) {
                var slot = new Slot(resource, entry.date(), period);
                if (unavailable.contains(slot)) {
                    Problem problem = resource.kind() == Kind.ROOM ? Problem.ROOM_UNAVAILABLE : Problem.TEACHER_UNAVAILABLE;
                    report(problem, entry.teachingClassId(), null, entry.date(), period, resource.code());
                }
                Long other = occupied.putIfAbsent(slot, entry.teachingClassId());
                if (other != null) {
                    Problem problem = switch (resource.kind()) {
                        case CLASS -> Problem.CLASS_OVERLAP;
                        case ROOM -> Problem.ROOM_OVERLAP;
                        case TEACHER -> Problem.TEACHER_OVERLAP;
                        case GROUP -> Problem.GROUP_OVERLAP;
                    };
                    report(problem, entry.teachingClassId(), other, entry.date(), period, resource.code());
                }
            }
        }
    }

    private void checkTravel() {
        timelines.forEach((key, timeline) -> {
            timeline.sort(Comparator.comparing(Entry::startsAt).thenComparing(Entry::endsAt));
            Entry previous = null;
            for (Entry entry : timeline) {
                if (previous != null && !previous.campusCode().equals(entry.campusCode())) {
                    long gap = ChronoUnit.SECONDS.between(previous.endsAt(), entry.startsAt());
                    if (gap >= 0 && gap < plan.campusTransferMinutes() * 60L) {
                        report(Problem.CAMPUS_TRANSFER, entry.teachingClassId(), previous.teachingClassId(),
                                entry.date(), entry.firstPeriod(), key.resource().kind() + "/" + key.resource().code());
                    }
                }
                if (previous == null || previous.endsAt().isBefore(entry.endsAt())) previous = entry;
            }
        });
    }

    private boolean inTerm(LocalDate date) {
        return !date.isBefore(term.starts()) && !date.isAfter(term.ends());
    }

    private void report(Problem problem, Long classId, Long other, LocalDate date, Integer period, String code) {
        conflicts.add(new Conflict(problem, classId, other, date, period, code));
    }

    private static String code(String text) {
        return text.strip().toUpperCase(Locale.ROOT);
    }

    record Analysis(List<Entry> entries, List<Conflict> conflicts, Map<Long, List<Long>> groups) {
        Check check(long revision) {
            return new Check(revision, entries.size(), conflicts);
        }
    }

    private enum Kind { CLASS, ROOM, TEACHER, GROUP }
    private record Resource(Kind kind, String code) {}
    private record Slot(Resource resource, LocalDate date, int period) {}
    private record DailyResource(Resource resource, LocalDate date) {}
    private record Range(int first, int last) {}
}

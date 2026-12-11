package com.dhu.courseselection.enrollment.selection.academic;

import com.dhu.courseselection.enrollment.selection.AcademicEligibility.Result;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Trusted, complete round catalog and the versioned facts used by submission and allocation. */
public record FirstRoundAcademicSnapshot(long roundId, long termId, long ruleVersion, Instant capturedAt,
        boolean catalogComplete, String catalogVersion, String registrationVersion, String transcriptVersion, String enrollmentVersion,
        String policyVersion, String operatorRef, long scheduleRevision, Set<String> acceptedTaskStatuses,
        Map<Long, TeachingClass> classes, Map<Long, Student> students, Map<String, CandidateRule> rules) {
    public FirstRoundAcademicSnapshot {
        require(catalogComplete && roundId > 0 && termId > 0 && ruleVersion > 0 && scheduleRevision > 0 && capturedAt != null);
        for (String reference : new String[]{catalogVersion, registrationVersion, transcriptVersion,
                enrollmentVersion, policyVersion, operatorRef}) require(text(reference));
        acceptedTaskStatuses = codes(acceptedTaskStatuses);
        require(!acceptedTaskStatuses.isEmpty());
        classes = Map.copyOf(classes);
        students = Map.copyOf(students);
        rules = Map.copyOf(rules);
        require(classes.keySet().stream().allMatch(id -> id > 0) && students.keySet().stream().allMatch(id -> id > 0));
        for (var key : rules.keySet()) {
            String[] parts = key.split("/", -1);
            require(parts.length == 2);
            long student = Long.parseLong(parts[0]);
            long section = Long.parseLong(parts[1]);
            require(key.equals(student + "/" + section) && students.containsKey(student) && classes.containsKey(section));
        }
    }

    public CandidateRule rule(long studentId, long classId) {
        return rules.get(studentId + "/" + classId);
    }

    public Result assess(long studentId, long classId) {
        var section = classes.get(classId);
        if (section == null) return Result.CLASS_NOT_FOUND;
        var student = students.get(studentId);
        var rule = rule(studentId, classId);
        if (student == null || rule == null) return Result.UNAVAILABLE;
        if (!section.termActive() || !student.active() || !student.registered()
                || !acceptedTaskStatuses.contains(section.taskStatus())
                || (section.restrictToTargetMajors() && !section.targetMajorCodes().contains(student.majorCode()))
                || (!section.allowedGradeYears().isEmpty() && !section.allowedGradeYears().contains(student.gradeYear()))
                || !student.completedCourses().containsAll(section.prerequisiteCourses())
                || (!rule.allowRetake() && student.completedCourses().contains(section.courseCode()))
                || student.confirmedCourses().contains(section.courseCode())
                || student.currentCredits().add(rule.courseCredits()).compareTo(student.creditLimit()) > 0
                || student.confirmedSlots().stream().anyMatch(taken -> section.slots().stream().anyMatch(taken::overlaps))) {
            return Result.INELIGIBLE;
        }
        return Result.ELIGIBLE;
    }

    public record TeachingClass(String courseCode, boolean termActive, String taskStatus, int capacity,
            int occupiedSeats, Set<String> targetMajorCodes, String majorPriority, boolean restrictToTargetMajors,
            Set<Integer> allowedGradeYears, long prerequisiteVersion, Set<String> prerequisiteCourses, List<Slot> slots) {
        public TeachingClass {
            require(text(courseCode) && text(taskStatus) && capacity >= 0 && occupiedSeats >= 0
                    && occupiedSeats <= capacity && prerequisiteVersion >= 0);
            allowedGradeYears = Set.copyOf(allowedGradeYears);
            require(allowedGradeYears.stream().allMatch(year -> year > 0));
            targetMajorCodes = codes(targetMajorCodes);
            prerequisiteCourses = codes(prerequisiteCourses);
            require(prerequisiteVersion != 0 || prerequisiteCourses.isEmpty());
            slots = List.copyOf(slots);
            require(!slots.isEmpty());
        }
    }

    public record Slot(LocalDate date, LocalTime startsAt, LocalTime endsAt) {
        public Slot {
            require(date != null && startsAt != null && endsAt != null && startsAt.isBefore(endsAt));
        }

        public boolean overlaps(Slot other) {
            return date.equals(other.date) && startsAt.isBefore(other.endsAt) && other.startsAt.isBefore(endsAt);
        }
    }

    public record Student(boolean active, boolean registered, int gradeYear, String majorCode,
            Set<String> completedCourses, Set<String> confirmedCourses, List<Slot> confirmedSlots,
            BigDecimal currentCredits, BigDecimal creditLimit) {
        public Student {
            require(gradeYear > 0 && text(majorCode) && nonNegative(currentCredits) && nonNegative(creditLimit));
            completedCourses = codes(completedCourses);
            confirmedCourses = codes(confirmedCourses);
            confirmedSlots = List.copyOf(confirmedSlots);
        }
    }

    /** The credit source is either a published plan or an explicitly reviewed round-specific override. */
    public record CandidateRule(int priorityTier, boolean allowRetake, BigDecimal courseCredits,
            Long planId, String creditSourceVersion) {
        public CandidateRule {
            require(priorityTier >= 0 && nonNegative(courseCredits) && (planId == null || planId > 0)
                    && text(creditSourceVersion));
        }
    }

    private static Set<String> codes(Set<String> values) {
        var result = Set.copyOf(values);
        require(result.stream().allMatch(FirstRoundAcademicSnapshot::text));
        return result;
    }

    private static boolean nonNegative(BigDecimal value) {
        return value != null && value.signum() >= 0;
    }

    private static boolean text(String value) {
        return value != null && !value.isBlank();
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Invalid first-round academic snapshot");
    }
}

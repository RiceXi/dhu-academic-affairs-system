package com.dhu.courseselection.campus.academic;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.dhu.courseselection.campus.academic.Scheduling.*;
import static com.dhu.courseselection.campus.academic.SchedulingStore.*;
import static org.assertj.core.api.Assertions.assertThat;

class ScheduleValidatorTest {
    @Test
    void findsALateRoomConflictInAFullSizeSemester() {
        LocalDate starts = LocalDate.of(2026, 9, 7);
        LocalDate holiday = starts.plusWeeks(2);
        var term = new Term(1, "SCALE-TERM", starts, starts.plusWeeks(16).minusDays(1));
        Map<Long, Section> enrolled = new LinkedHashMap<>();
        List<String> teacherCodes = new ArrayList<>();
        List<Room> rooms = new ArrayList<>();
        List<ClassPlan> sections = new ArrayList<>();
        for (long number = 1; number <= 1500; number++) {
            String teacherCode = "T-" + number;
            String roomCode = "ROOM-" + number;
            teacherCodes.add(teacherCode);
            rooms.add(new Room(roomCode, "SONG", "NORMAL", 60));
            enrolled.put(number, new Section(number, 35, List.of(new Teacher(number, teacherCode, true))));
            sections.add(new ClassPlan(number, null, List.of(), List.of(
                    new Meeting(number == 1500 ? "ROOM-1" : roomCode, 1, 16, WeekPattern.ALL, 1, List.of(1)))));
        }
        var plan = new Plan(new Calendar(starts, 16, List.of(holiday)),
                List.of(new Period(1, LocalTime.of(8, 0), LocalTime.of(8, 45))), rooms, sections, null, null);

        var result = new ScheduleValidator(term, plan, enrolled, Map.of(), teacherCodes).run();

        assertThat(result.entries()).hasSize(22500);
        assertThat(result.conflicts()).hasSize(15).allSatisfy(conflict -> {
            assertThat(conflict.code()).isEqualTo(Problem.ROOM_OVERLAP);
            assertThat(conflict.teachingClassId()).isEqualTo(1500L);
            assertThat(conflict.otherClassId()).isEqualTo(1L);
            assertThat(conflict.date()).isNotEqualTo(holiday);
        });
    }
}

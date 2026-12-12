package com.dhu.courseselection.campus.academic;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.dhu.courseselection.campus.academic.TeachingTask.WholeNumber;
import com.dhu.courseselection.common.api.PageResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

final class Scheduling {
    private static final String CODE = "[A-Za-z0-9][A-Za-z0-9._-]{0,39}";

    private Scheduling() {
    }

    @Schema(name = "ScheduleDraftRequest")
    record DraftRequest(@JsonDeserialize(using = WholeLong.class) @NotNull @PositiveOrZero Long baseRevision,
                        @NotNull @Valid Plan plan) {
    }

    record Plan(
            @NotNull @Valid Calendar calendar,
            @NotNull @Size(max = 99) List<@NotNull @Valid Period> periods,
            @NotNull List<@NotNull @Valid Room> rooms,
            @NotNull List<@NotNull @Valid ClassPlan> classes,
            @Size(max = 5000) List<@NotNull @Valid Unavailable> unavailable,
            @JsonDeserialize(using = WholeNumber.class) @Min(0) @Max(180) Integer campusTransferMinutes
    ) {
        Plan {
            if (unavailable == null) unavailable = List.of();
            if (campusTransferMinutes == null) campusTransferMinutes = 0;
        }
    }

    record Calendar(
            @NotNull LocalDate firstMonday,
            @JsonDeserialize(using = WholeNumber.class) @NotNull @Min(1) @Max(53) Integer weeks,
            @Size(max = 371) List<@NotNull LocalDate> closedDates
    ) {
        Calendar {
            if (closedDates == null) closedDates = List.of();
        }
    }

    record Period(@JsonDeserialize(using = WholeNumber.class) @NotNull @Min(1) @Max(99) Integer number,
                  @NotNull LocalTime startsAt, @NotNull LocalTime endsAt) {
    }

    record Room(
            @NotBlank @Size(max = 100) String code, @NotBlank @Pattern(regexp = CODE) String campusCode,
            @NotBlank @Pattern(regexp = CODE) String type,
            @JsonDeserialize(using = WholeNumber.class) @NotNull @Positive Integer capacity
    ) {
    }

    record ClassPlan(
            @JsonDeserialize(using = WholeLong.class) @NotNull @Positive Long teachingClassId,
            @Pattern(regexp = CODE) String requiredRoomType,
            @Size(max = 100) List<@NotBlank @Pattern(regexp = CODE) String> classGroupCodes,
            @NotNull @Size(max = 100) List<@NotNull @Valid Meeting> meetings
    ) {
        ClassPlan {
            if (classGroupCodes == null) classGroupCodes = List.of();
        }
    }

    enum WeekPattern { ALL, ODD, EVEN }

    @Schema(name = "ScheduleMeeting")
    record Meeting(
            @NotBlank @Size(max = 100) String roomCode,
            @JsonDeserialize(using = WholeNumber.class) @NotNull @Min(1) @Max(53) Integer firstWeek,
            @JsonDeserialize(using = WholeNumber.class) @NotNull @Min(1) @Max(53) Integer lastWeek,
            @NotNull WeekPattern weekPattern,
            @JsonDeserialize(using = WholeNumber.class) @NotNull @Min(1) @Max(7) Integer dayOfWeek,
            @JsonDeserialize(contentUsing = WholeNumber.class)
            @NotNull @Size(min = 1, max = 99) List<@NotNull @Min(1) @Max(99) Integer> periods
    ) {
    }

    enum ResourceKind { ROOM, TEACHER }

    record Unavailable(
            @NotNull ResourceKind kind, @NotBlank @Size(max = 100) String resourceCode, @NotNull LocalDate date,
            @JsonDeserialize(contentUsing = WholeNumber.class)
            @NotNull @Size(min = 1, max = 99) List<@NotNull @Min(1) @Max(99) Integer> periods
    ) {
    }

    enum PersonKind { TEACHER, STUDENT }

    record BindingRequest(@NotNull PersonKind kind, @NotBlank @Pattern(regexp = CODE) String code) {
    }

    record RevisionRequest(@NotBlank @Pattern(regexp = CODE) String termCode,
                           @JsonDeserialize(using = WholeLong.class) @NotNull @Positive Long revision) {
    }

    record DraftView(String termCode, long revision, Long publishedRevision, Plan plan) {
    }

    enum Problem {
        INVALID_CALENDAR, DUPLICATE_DATE, INVALID_PERIOD, OVERLAPPING_PERIODS, DUPLICATE_PERIOD,
        INVALID_ROOM, DUPLICATE_ROOM, INVALID_UNAVAILABLE, NO_TEACHING_CLASSES, UNKNOWN_CLASS, DUPLICATE_CLASS,
        UNSCHEDULED_CLASS, UNKNOWN_GROUP, MISSING_TEACHER, INACTIVE_TEACHER, UNKNOWN_ROOM, ROOM_CAPACITY, ROOM_TYPE,
        INVALID_WEEKS, UNKNOWN_PERIOD, NO_TEACHING_DATES, CLASS_OVERLAP, ROOM_OVERLAP, TEACHER_OVERLAP,
        GROUP_OVERLAP, ROOM_UNAVAILABLE, TEACHER_UNAVAILABLE, CAMPUS_TRANSFER
    }

    record Conflict(Problem code, Long teachingClassId, Long otherClassId, LocalDate date,
                    Integer period, String resourceCode) {
    }

    record Check(long revision, int entryCount, List<Conflict> conflicts) {
    }

    record Publication(long id, long revision, int entryCount, Instant publishedAt) {
    }

    record PublishResult(Publication publication, boolean reused, Check check) {
    }

    record PublishedWeek(String termCode, long revision, int week, PageResponse<Lesson> lessons) {}

    record Timetable(String termCode, long revision, int week, List<Lesson> lessons, ScheduleChanges changes) {
    }

    @Schema(description = "同周课次相对上一已发布版本的变化，按当前账号可见教学班计算")
    record ScheduleChanges(List<Lesson> added, List<Lesson> removed) {
    }

    record Lesson(long teachingClassId, String courseCode, String courseName, String selectionNo, String classNo,
                  LocalDate date, int firstPeriod, int lastPeriod, LocalTime startsAt, LocalTime endsAt,
                  String roomCode, String campusCode) {
    }

    record Entry(long teachingClassId, int week, LocalDate date, int firstPeriod, int lastPeriod,
                 LocalTime startsAt, LocalTime endsAt, String roomCode, String campusCode) {
    }

    static final class WholeLong extends JsonDeserializer<Long> {
        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return (Long) context.handleUnexpectedToken(Long.class, parser);
            }
            return parser.getLongValue();
        }
    }
}

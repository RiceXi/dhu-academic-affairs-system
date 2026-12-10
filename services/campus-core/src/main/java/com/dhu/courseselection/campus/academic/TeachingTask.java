package com.dhu.courseselection.campus.academic;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.io.IOException;
import java.util.List;

final class TeachingTask {
    private static final String CODE = "[A-Za-z0-9][A-Za-z0-9._-]{0,39}";
    private static final String IDENTIFIER = "[A-Za-z0-9][A-Za-z0-9._-]{0,63}";

    private TeachingTask() {
    }

    record Request(
            @NotBlank @Pattern(regexp = CODE) String termCode,
            @NotBlank @Pattern(regexp = IDENTIFIER) String courseCode,
            @NotBlank @Size(max = 200) String courseName,
            @NotBlank @Pattern(regexp = CODE) String departmentCode,
            @Valid CurriculumPlan.Source source,
            @NotNull @Size(min = 1, max = 500) List<@NotNull @Valid Section> classes
    ) {
    }

    record Section(
            @Pattern(regexp = IDENTIFIER) String selectionNo,
            @Pattern(regexp = IDENTIFIER) String classNo,
            @JsonDeserialize(using = WholeNumber.class) @NotNull @Min(0) Integer capacity,
            @JsonDeserialize(using = WholeNumber.class) @Min(0) Integer appliedCount,
            @JsonDeserialize(using = WholeNumber.class) @Min(0) Integer enrolledCount,
            @Size(max = 500) String majorPriority,
            @Size(max = 30) List<@NotBlank @Pattern(regexp = CODE) String> teacherCodes,
            @Size(max = 200) List<@NotBlank @Pattern(regexp = CODE) String> majorCodes,
            @Size(max = 100) List<@NotNull @Valid Meeting> meetings,
            @Valid Location sourceLocation
    ) {
    }

    record ClassEdit(
            @JsonDeserialize(using = WholeNumber.class) @NotNull @Min(0) Integer baseVersion,
            @JsonDeserialize(using = WholeNumber.class) @NotNull @Min(0) Integer capacity,
            @Size(max = 500) String majorPriority,
            @NotNull @Size(max = 30) List<@NotBlank @Pattern(regexp = CODE) String> teacherCodes,
            @NotNull @Size(max = 200) List<@NotBlank @Pattern(regexp = CODE) String> majorCodes,
            @NotNull @Size(max = 100) List<@NotNull @Valid Meeting> meetings
    ) {
    }

    @Schema(name = "TeachingClassMeeting")
    record Meeting(
            @JsonDeserialize(using = WholeNumber.class) @NotNull @Min(1) @Max(53) Integer firstWeek,
            @JsonDeserialize(using = WholeNumber.class) @NotNull @Min(1) @Max(53) Integer lastWeek,
            @NotBlank @Pattern(regexp = "ALL|ODD|EVEN") String weekPattern,
            @JsonDeserialize(using = WholeNumber.class) @NotNull @Min(1) @Max(7) Integer dayOfWeek,
            @JsonDeserialize(contentUsing = WholeNumber.class)
            @NotNull @Size(min = 1, max = 99) List<@NotNull @Min(1) @Max(99) Integer> periods,
            @Size(max = 100) String campus,
            @Size(max = 100) String room
    ) {
    }

    @Schema(name = "TeachingSourceLocation")
    record Location(@Positive Integer table, @Positive Integer row) {
    }

    record Summary(long id, String termCode, String courseCode, String courseName,
                   String departmentCode, String status) {
    }

    record ClassDetail(long id, int version, Section section) {
    }

    record Detail(Summary task, CurriculumPlan.Source source, List<ClassDetail> classes) {
    }

    record Result(Detail draft, boolean reused) {
    }

    // Integer input must not silently truncate a fractional capacity or period.
    static final class WholeNumber extends JsonDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return (Integer) context.handleUnexpectedToken(Integer.class, parser);
            }
            return parser.getIntValue();
        }
    }
}

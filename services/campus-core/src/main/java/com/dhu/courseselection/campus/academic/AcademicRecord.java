package com.dhu.courseselection.campus.academic;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

public record AcademicRecord(
        long id,
        String code,
        String name,
        Long parentId,
        Integer gradeYear,
        LocalDate startsOn,
        LocalDate endsOn,
        boolean active,
        long version
) {

    public record WriteRequest(
            @NotBlank @Pattern(regexp = "[A-Z0-9][A-Z0-9._-]{0,39}") String code,
            @NotBlank @Size(max = 100) String name,
            @Schema(description = "专业/教师的院系 ID，班级的专业 ID，或学生的班级 ID")
            @Positive Long parentId,
            @Schema(description = "仅班级使用") @Min(1900) @Max(9999) Integer gradeYear,
            @Schema(description = "仅学期使用") LocalDate startsOn,
            @Schema(description = "仅学期使用") LocalDate endsOn,
            @NotNull Boolean active,
            @Schema(description = "更新时必填，使用上次读取的版本号") @PositiveOrZero Long version
    ) {
    }
}

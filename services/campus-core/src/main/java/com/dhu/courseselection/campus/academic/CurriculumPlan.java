package com.dhu.courseselection.campus.academic;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

final class CurriculumPlan {
    private CurriculumPlan() {
    }

    @Schema(name = "CurriculumDraftRequest")
    record DraftRequest(
            @NotNull @Min(1900) @Max(9999) Integer gradeYear,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,39}") String majorCode,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,63}") String planVersion,
            LocalDate effectiveFrom, LocalDate effectiveTo,
            @PositiveOrZero @Digits(integer = 4, fraction = 3) BigDecimal totalCredits,
            @NotNull @Valid Source source,
            @NotNull @Size(min = 1, max = 2000) List<@NotNull @Valid Course> courses
    ) {
    }

    record Course(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,63}") String courseCode,
            @NotBlank @Size(max = 200) String courseName,
            @NotNull @PositiveOrZero @Digits(integer = 4, fraction = 3) BigDecimal credits,
            @NotBlank @Pattern(regexp = "[1-4][AaBb]") String suggestedTerm,
            @Size(max = 100) String category, @Size(max = 24) String courseNature,
            @Valid Hours hours, @Valid Location sourceLocation
    ) {
    }

    record Hours(
            @PositiveOrZero @Max(32767) @Digits(integer = 5, fraction = 0) BigDecimal total,
            @PositiveOrZero @Max(32767) @Digits(integer = 5, fraction = 0) BigDecimal inClass,
            @PositiveOrZero @Max(32767) @Digits(integer = 5, fraction = 0) BigDecimal outClass,
            @PositiveOrZero @Max(32767) @Digits(integer = 5, fraction = 0) BigDecimal computer,
            @PositiveOrZero @Max(32767) @Digits(integer = 5, fraction = 0) BigDecimal lab
    ) {
    }

    @Schema(name = "CurriculumSourceLocation")
    record Location(@Positive Integer page, @Positive Integer table, @Positive Integer row) {
    }

    record Source(
            @NotBlank @Pattern(regexp = "[a-z][a-z0-9-]{0,39}") String sourceId,
            @NotBlank @Size(max = 2048) String sourceUrl,
            @NotBlank @Size(max = 40) String fetchedAt,
            @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String contentHash,
            @NotBlank @Size(max = 64) String parserVersion,
            @NotBlank @Size(max = 255) String rawFileId
    ) {
    }

    record Draft(long id, int gradeYear, String majorCode, String planVersion, LocalDate effectiveFrom,
                 LocalDate effectiveTo, BigDecimal totalCredits, String status, Source source, List<Course> courses) {
    }

    record Review(Location sourceLocation, String field, String reason) {
    }

    record Modification(Course before, Course after) {
    }

    record Preview(Long existingPlanId, List<Course> added, List<Modification> modified, List<Course> missing,
                   int unchanged, boolean planMetadataChanged, List<Review> reviewItems) {
    }

    record SaveResult(Draft draft, boolean reused) {
    }

    record Version(long id, int gradeYear, String majorCode, String planVersion, LocalDate effectiveFrom,
                   LocalDate effectiveTo, BigDecimal totalCredits, String status) {
    }

    record PublishRequest(@NotNull @PositiveOrZero Long basePlanId) {
    }

    record PublishedPlan(Version version, List<PublishedCourse> courses) {
    }

    record PublishedCredit(long planId, String planVersion, BigDecimal credits) {
    }

    record PublishedCourse(String courseCode, String courseName, BigDecimal credits, String suggestedTerm,
                           String category, String courseNature, Hours hours) {
    }
}

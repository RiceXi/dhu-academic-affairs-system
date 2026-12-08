package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.campus.identity.IdentityDirectory;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TreeMap;

import static com.dhu.courseselection.campus.academic.CurriculumPlan.*;

@Service
class CurriculumPlanService {
    private static final Location EMPTY_LOCATION = new Location(null, null, null);
    private static final Hours EMPTY_HOURS = new Hours(null, null, null, null, null);
    private final CurriculumPlanStore store;
    private final AuditLogService audit;
    private final IdentityDirectory identities;

    CurriculumPlanService(CurriculumPlanStore store, AuditLogService audit, IdentityDirectory identities) {
        this.store = store;
        this.audit = audit;
        this.identities = identities;
    }

    @Transactional(readOnly = true)
    public Preview preview(DraftRequest request) {
        var normalized = normalize(request);
        var major = store.findMajor(normalized.request().majorCode(), false);
        var reviews = new ArrayList<>(normalized.reviews());
        if (major.isEmpty()) {
            reviews.add(new Review(null, "majorCode", "UNKNOWN_MAJOR"));
        }
        var existing = major.flatMap(id -> store.findVersion(id, normalized.request())).orElse(null);
        return compare(normalized.request(), existing, reviews);
    }

    @Transactional
    public SaveResult save(DraftRequest request, String actor) {
        var normalized = normalize(request);
        if (!normalized.reviews().isEmpty()) {
            throw validation("培养方案存在待复核字段，请先查看预览");
        }
        DraftRequest draft = normalized.request();
        // Serializes writes for every version of this major, including a version that does not exist yet.
        long majorId = store.findMajor(draft.majorCode(), true)
                .orElseThrow(() -> validation("培养方案所属专业不存在"));
        var existing = store.findVersion(majorId, draft);
        if (existing.isPresent()) {
            var changes = compare(draft, existing.get(), List.of());
            if (changes.planMetadataChanged() || !changes.added().isEmpty() || !changes.modified().isEmpty()
                    || !changes.missing().isEmpty()) {
                throw new BusinessException(ErrorCode.CONFLICT, "同一方案版本已有不同内容，请检查差异或使用新版本");
            }
            return new SaveResult(existing.get(), true);
        }
        long id = store.insert(majorId, draft);
        audit.recordInCurrentTransaction("CURRICULUM_DRAFT_CREATE", actor, "curriculum/plans/" + id);
        return new SaveResult(get(id), false);
    }

    @Transactional(readOnly = true)
    public Draft get(long id) {
        return store.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "培养方案不存在"));
    }

    @Transactional(readOnly = true)
    public List<Version> versions(String majorCode, int gradeYear) {
        return store.versions(majorCode.toUpperCase(Locale.ROOT), gradeYear);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Version publish(long id, long basePlanId, String actor) {
        var target = version(id);
        // Serialize version switches even when there is no current published plan to lock.
        long majorId = store.findMajor(target.majorCode(), true).orElseThrow();
        long current = store.publishedId(majorId, target.gradeYear()).orElse(0L);
        if (current == id) {
            return version(id);
        }
        if (current != basePlanId) {
            throw new BusinessException(ErrorCode.CONFLICT, "已发布版本已变化，请刷新方案列表后重试");
        }
        if (current != 0) {
            store.archive(current);
        }
        if (!store.publishDraft(id)) {
            throw new BusinessException(ErrorCode.CONFLICT, "只能发布草稿版本");
        }
        audit.recordInCurrentTransaction("CURRICULUM_PLAN_PUBLISH", actor, "curriculum/plans/" + id);
        return version(id);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PublishedPlan publishedForStudent(String username) {
        return identities.activeAccount(username)
                .filter(account -> account.roles().contains("STUDENT"))
                .flatMap(account -> store.publishedForStudent(account.id()))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "未找到本人适用的已发布培养方案"));
    }

    private Version version(long id) {
        return store.findVersionById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "培养方案不存在"));
    }

    private Normalized normalize(DraftRequest request) {
        List<Review> reviews = new ArrayList<>();
        LocalDate from = request.effectiveFrom();
        LocalDate to = request.effectiveTo();
        if (!supportedDate(from) || !supportedDate(to) || (from != null && to != null && from.isAfter(to))) {
            reviews.add(new Review(null, "effectiveFrom/effectiveTo", "INVALID_EFFECTIVE_DATES"));
        }
        Source source = AcademicImportSource.normalize(request.source(),
                (field, reason) -> reviews.add(new Review(null, field, reason)));
        var courses = new TreeMap<String, Course>();
        for (Course course : request.courses()) {
            String code = course.courseCode().toUpperCase(Locale.ROOT);
            var location = course.sourceLocation() == null ? EMPTY_LOCATION : course.sourceLocation();
            String nature = nullableText(course.courseNature());
            String natureCode = nature == null ? null : switch (nature.toUpperCase(Locale.ROOT)) {
                case "必修", "REQUIRED" -> "REQUIRED";
                case "选修", "ELECTIVE" -> "ELECTIVE";
                case "限选", "限制选修", "RESTRICTED_ELECTIVE" -> "RESTRICTED_ELECTIVE";
                default -> null;
            };
            if (nature != null && natureCode == null) {
                reviews.add(new Review(location, "courseNature", "UNKNOWN_COURSE_NATURE"));
            }
            var normalized = new Course(code, course.courseName().strip(), decimal(course.credits()),
                    course.suggestedTerm().toUpperCase(Locale.ROOT), nullableText(course.category()), natureCode,
                    normalizeHours(course.hours()), location);
            if (courses.putIfAbsent(code, normalized) != null) {
                reviews.add(new Review(location, "courseCode", "DUPLICATE_PLAN_COURSE"));
            }
        }
        var draft = new DraftRequest(request.gradeYear(), request.majorCode().toUpperCase(Locale.ROOT),
                request.planVersion().toUpperCase(Locale.ROOT), from, to, decimal(request.totalCredits()), source,
                List.copyOf(courses.values()));
        return new Normalized(draft, reviews);
    }

    private Preview compare(DraftRequest proposed, Draft existing, List<Review> reviews) {
        var remaining = new TreeMap<String, Course>();
        if (existing != null) {
            existing.courses().forEach(course -> remaining.put(course.courseCode(), course));
        }
        List<Course> added = new ArrayList<>();
        List<Modification> modified = new ArrayList<>();
        int unchanged = 0;
        for (Course course : proposed.courses()) {
            Course before = remaining.remove(course.courseCode());
            if (before == null) {
                added.add(course);
            } else if (sameCourse(before, course)) {
                unchanged++;
            } else {
                modified.add(new Modification(before, course));
            }
        }
        boolean metadataChanged = existing != null && (!Objects.equals(existing.effectiveFrom(), proposed.effectiveFrom())
                || !Objects.equals(existing.effectiveTo(), proposed.effectiveTo())
                || !Objects.equals(existing.totalCredits(), proposed.totalCredits()));
        return new Preview(existing == null ? null : existing.id(), added, modified, List.copyOf(remaining.values()),
                unchanged, metadataChanged, reviews);
    }

    private boolean sameCourse(Course before, Course after) {
        return before.courseName().equals(after.courseName()) && before.credits().equals(after.credits())
                && before.suggestedTerm().equals(after.suggestedTerm()) && Objects.equals(before.category(), after.category())
                && Objects.equals(before.courseNature(), after.courseNature()) && before.hours().equals(after.hours());
    }

    private static String nullableText(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static Hours normalizeHours(Hours hours) {
        if (hours == null) return EMPTY_HOURS;
        return new Hours(whole(hours.total()), whole(hours.inClass()), whole(hours.outClass()), whole(hours.computer()),
                whole(hours.lab()));
    }

    private static BigDecimal whole(BigDecimal value) {
        return value == null ? null : value.setScale(0);
    }

    private static BigDecimal decimal(BigDecimal value) {
        return value == null ? null : value.setScale(3);
    }

    private static boolean supportedDate(LocalDate date) {
        return date == null || date.getYear() >= 1000 && date.getYear() <= 9999;
    }

    private static BusinessException validation(String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, message);
    }

    private record Normalized(DraftRequest request, List<Review> reviews) {
    }
}

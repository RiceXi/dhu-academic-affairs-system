package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.campus.identity.IdentityDirectory;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import static com.dhu.courseselection.campus.academic.Scheduling.*;
import static com.dhu.courseselection.campus.academic.SchedulingStore.StoredDraft;
import static com.dhu.courseselection.campus.academic.SchedulingStore.Term;

@Service
class SchedulingService {
    private final SchedulingStore store;
    private final AuditLogService audit;
    private final IdentityDirectory identities;
    private final TimetableEnrollmentClient enrollments;

    SchedulingService(SchedulingStore store, AuditLogService audit, IdentityDirectory identities,
                      TimetableEnrollmentClient enrollments) {
        this.store = store;
        this.audit = audit;
        this.identities = identities;
        this.enrollments = enrollments;
    }

    @Transactional
    public DraftView save(String termCode, DraftRequest request, String actor) {
        var term = term(termCode, true);
        var saved = store.draft(term.id());
        if (saved.filter(draft -> draft.plan().equals(request.plan())).isPresent()) {
            return view(term, saved.get());
        }
        long revision = saved.map(StoredDraft::revision).orElse(0L);
        if (request.baseRevision() != revision) throw conflict("排课草稿已更新，请先读取当前版本");
        var next = new StoredDraft(revision + 1, request.plan());
        store.saveDraft(term.id(), next.revision(), next.plan());
        audit.recordInCurrentTransaction("SCHEDULE_DRAFT_SAVE", actor, resource(term, next.revision()));
        return view(term, next);
    }

    @Transactional(readOnly = true)
    public DraftView draft(String code) {
        var term = term(code, false);
        return view(term, requireDraft(term));
    }

    @Transactional(readOnly = true)
    public Check check(RevisionRequest request) {
        var term = term(request.termCode(), false);
        var draft = current(term, request.revision());
        return new ScheduleValidator(term, draft.plan(), store.sections(term.id()), store.classGroups(),
                store.activeTeacherCodes()).run().check(draft.revision());
    }

    @Transactional
    public PublishResult publish(RevisionRequest request, String actor) {
        // Teaching imports and draft updates use the same term lock as publication.
        var term = term(request.termCode(), true);
        var latest = store.latest(term.id());
        if (latest.isPresent() && latest.get().revision() == request.revision()) {
            var published = latest.get();
            return new PublishResult(published, true,
                    new Check(published.revision(), published.entryCount(), List.of()));
        }
        var draft = current(term, request.revision());
        var sections = store.sections(term.id());
        var checked = new ScheduleValidator(term, draft.plan(), sections, store.classGroups(),
                store.activeTeacherCodes()).run();
        var response = checked.check(draft.revision());
        if (!response.conflicts().isEmpty()) return new PublishResult(null, false, response);

        var publication = store.publish(term.id(), draft.revision(), actor, checked.entries(), sections,
                checked.groups());
        audit.recordInCurrentTransaction("SCHEDULE_PUBLISH", actor, resource(term, draft.revision()));
        return new PublishResult(publication, false, response);
    }

    @Transactional
    public boolean bind(String username, BindingRequest request, String actor) {
        if (username.isBlank() || username.length() > 64) throw invalid("账号格式不正确");
        var account = identities.lockActiveAccount(username).orElseThrow(() -> invalid("账号不存在或未启用"));
        if (!account.roles().contains(request.kind().name())) throw invalid("账号角色与课表身份不匹配");
        long person = store.personId(request.kind(), request.code().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> invalid("教务档案不存在或未启用"));
        try {
            if (!store.bind(account.id(), request.kind(), person)) return false;
        } catch (DuplicateKeyException duplicate) {
            throw conflict("该教务档案已经关联其他账号");
        }
        audit.recordInCurrentTransaction("TIMETABLE_ACCOUNT_BIND", actor, "timetable/accounts/" + account.id());
        return true;
    }

    public Timetable timetable(String termCode, int week, String username, String accessToken) {
        if (week < 1 || week > 53) throw invalid("周次必须在 1 到 53 之间");
        var audience = identities.activeAccount(username)
                .flatMap(account -> store.audience(account.id()).filter(value -> account.roles().contains(
                        value.teacher() == null ? PersonKind.STUDENT.name() : PersonKind.TEACHER.name())))
                .orElseThrow(() -> new BusinessException(ErrorCode.FORBIDDEN, "当前账号未关联有效的课表身份"));
        var term = term(termCode, false);
        var publication = store.latest(term.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "学期课表尚未发布"));
        var classIds = audience.teacher() == null && enrollments.configured()
                ? enrollments.confirmedClasses(accessToken) : null;
        var lessons = visibleLessons(publication.id(), week, audience, classIds);
        var changes = store.previousPublicationId(term.id(), publication.revision())
                .map(previousId -> {
                    var previous = visibleLessons(previousId, week, audience, classIds);
                    return new ScheduleChanges(changedLessons(week, lessons, previous),
                            changedLessons(week, previous, lessons));
                }).orElseGet(() -> new ScheduleChanges(List.of(), List.of()));
        return new Timetable(term.code(), publication.revision(), week, lessons, changes);
    }

    private List<Lesson> visibleLessons(long publication, int week, SchedulingStore.Audience audience,
                                        List<Long> confirmedClasses) {
        return confirmedClasses == null ? store.timetable(publication, week, audience)
                : store.enrolledTimetable(publication, week, confirmedClasses);
    }

    private List<Lesson> changedLessons(int week, List<Lesson> candidate, List<Lesson> baseline) {
        var slots = baseline.stream().map(lesson -> slot(week, lesson)).collect(Collectors.toSet());
        return candidate.stream().filter(lesson -> !slots.contains(slot(week, lesson))).toList();
    }

    private Entry slot(int week, Lesson lesson) {
        return new Entry(lesson.teachingClassId(), week, lesson.date(), lesson.firstPeriod(), lesson.lastPeriod(),
                lesson.startsAt(), lesson.endsAt(), lesson.roomCode(), lesson.campusCode());
    }

    @Transactional(readOnly = true)
    public PublishedWeek publishedWeek(String termCode, int week, String courseCode, int page, int size) {
        if (week < 1 || week > 53 || page < 1 || size < 1 || size > 100 || courseCode.length() > 64) {
            throw invalid("周次、课程编号或分页参数不正确");
        }
        var term = term(termCode, false);
        var publication = store.latest(term.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "学期课表尚未发布"));
        return new PublishedWeek(term.code(), publication.revision(), week,
                store.publishedWeek(publication.id(), week, courseCode.trim(), page, size));
    }

    private DraftView view(Term term, StoredDraft draft) {
        return new DraftView(term.code(), draft.revision(), store.latest(term.id()).map(Publication::revision).orElse(null),
                draft.plan());
    }

    private StoredDraft current(Term term, long revision) {
        var draft = requireDraft(term);
        if (draft.revision() != revision) throw conflict("排课草稿已更新，请先读取当前版本");
        return draft;
    }

    private StoredDraft requireDraft(Term term) {
        return store.draft(term.id()).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "学期排课草稿不存在"));
    }

    private Term term(String code, boolean lock) {
        if (!code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,39}")) throw invalid("学期编号格式不正确");
        return store.term(code.toUpperCase(Locale.ROOT), lock)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "学期不存在"));
    }

    private static String resource(Term term, long revision) {
        return "schedule/" + term.code() + "/" + revision;
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(ErrorCode.CONFLICT, message);
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, message);
    }
}

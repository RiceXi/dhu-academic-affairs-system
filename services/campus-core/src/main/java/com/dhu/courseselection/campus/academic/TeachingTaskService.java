package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.api.PageResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static com.dhu.courseselection.campus.academic.TeachingTask.*;

@Service
class TeachingTaskService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Comparator<Meeting> MEETING_ORDER = Comparator.comparing(Meeting::dayOfWeek)
            .thenComparing(Meeting::firstWeek).thenComparing(Meeting::lastWeek).thenComparing(Meeting::weekPattern)
            .thenComparing(meeting -> meeting.periods().toString())
            .thenComparing(meeting -> Objects.toString(meeting.campus(), ""))
            .thenComparing(meeting -> Objects.toString(meeting.room(), ""));
    private final TeachingTaskStore store;
    private final AuditLogService audit;

    TeachingTaskService(TeachingTaskStore store, AuditLogService audit) {
        this.store = store;
        this.audit = audit;
    }

    @Transactional
    public Result save(Request input, String actor) {
        Request request = normalize(input);
        String fingerprint = fingerprint(request);
        // Serializes drafts in the same term, so both new scopes and selection numbers are checked consistently.
        long termId = store.lockTerm(request.termCode());
        long department = store.departmentId(request.departmentCode());
        var existing = store.find(termId, request.courseCode(), department);
        if (existing.isPresent()) {
            if (!existing.get().fingerprint().equals(fingerprint)) {
                throw conflict("同一学期、课程和学院已有不同教学任务");
            }
            return new Result(get(existing.get().id()), true);
        }
        long id;
        try {
            id = store.insert(request, termId, department, fingerprint);
        } catch (DuplicateKeyException duplicate) {
            throw conflict("该学期已有相同选课序号，或教学任务中存在重复班级");
        }
        audit.recordInCurrentTransaction("TEACHING_TASK_DRAFT_CREATE", actor, "teaching/tasks/" + id);
        return new Result(get(id), false);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail get(long id) {
        return store.get(id).orElseThrow(TeachingTaskService::taskNotFound);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ClassDetail editClass(long taskId, long classId, ClassEdit edit, String actor) {
        long termId = store.lockTerm(store.termCode(taskId).orElseThrow(TeachingTaskService::taskNotFound));
        var task = get(taskId);
        var current = task.classes().stream().filter(section -> section.id() == classId).findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "指定教学任务下不存在该教学班"));
        var old = current.section();
        var revised = normalizeSection(new Section(old.selectionNo(), old.classNo(), edit.capacity(),
                old.appliedCount(), old.enrolledCount(), edit.majorPriority(), edit.teacherCodes(),
                edit.majorCodes(), edit.meetings(), old.sourceLocation()));
        if (old.equals(revised)) {
            return current;
        }
        if (current.version() != edit.baseVersion()) {
            throw conflict("教学班版本已变化，请刷新草稿后重试");
        }
        if (!task.task().status().equals("DRAFT") || store.hasPublishedSchedule(termId)) {
            throw conflict("学期课表已发布或教学任务已结束草稿阶段，无法修改教学班");
        }
        store.updateClass(classId, revised);
        audit.recordInCurrentTransaction("TEACHING_CLASS_DRAFT_UPDATE", actor,
                "teaching/tasks/" + taskId + "/classes/" + classId);
        return new ClassDetail(classId, current.version() + 1, revised);
    }

    @Transactional(readOnly = true)
    public PageResponse<Summary> list(String term, String course, int page, int size) {
        if (page < 1 || size < 1 || size > 100 || !term.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,39}")
                || course != null && !course.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
            throw invalid("分页参数、学期编号或课程编号格式不正确");
        }
        return store.list(upper(term), upper(course), page, size);
    }

    private Request normalize(Request request) {
        var source = request.source() == null ? null : AcademicImportSource.normalize(request.source(),
                (field, reason) -> { throw invalid(field + " " + reason); });
        var classNos = new HashSet<String>();
        var selectionNos = new HashSet<String>();
        List<Section> classes = new ArrayList<>();
        for (Section draft : request.classes()) {
            String selection = upper(draft.selectionNo());
            String classNo = upper(draft.classNo());
            if (selection == null && classNo == null) throw invalid("教学班缺少选课序号和班级序号");
            if (selection != null && !selectionNos.add(selection) || classNo != null && !classNos.add(classNo)) {
                throw invalid("教学任务内存在重复的选课序号或班级序号");
            }
            classes.add(normalizeSection(draft));
        }
        var identifierOrder = Comparator.nullsLast(Comparator.<String>naturalOrder());
        classes.sort(Comparator.comparing(Section::selectionNo, identifierOrder)
                .thenComparing(Section::classNo, identifierOrder));
        return new Request(upper(request.termCode()), upper(request.courseCode()), request.courseName().strip(),
                upper(request.departmentCode()), source, classes);
    }

    private Section normalizeSection(Section draft) {
        if (draft.enrolledCount() != null && draft.enrolledCount() > draft.capacity()) {
            throw invalid("教学班已录人数超过容量");
        }
        return new Section(upper(draft.selectionNo()), upper(draft.classNo()), draft.capacity(), draft.appliedCount(),
                draft.enrolledCount(), text(draft.majorPriority()), codes(draft.teacherCodes()), codes(draft.majorCodes()),
                meetings(draft.meetings()), draft.sourceLocation());
    }

    private List<Meeting> meetings(List<Meeting> requested) {
        if (requested == null) return List.of();
        var unique = new HashSet<Meeting>();
        for (Meeting meeting : requested) {
            int first = meeting.firstWeek();
            int last = meeting.lastWeek();
            if (first > last || first == last && (
                    meeting.weekPattern().equals("ODD") && first % 2 == 0
                            || meeting.weekPattern().equals("EVEN") && first % 2 != 0)) {
                throw invalid("上课周次范围与单双周不匹配");
            }
            List<Integer> periods = meeting.periods().stream().distinct().sorted().toList();
            if (periods.size() != meeting.periods().size()) throw invalid("上课安排存在重复节次");
            var normalized = new Meeting(first, last, meeting.weekPattern(), meeting.dayOfWeek(),
                    periods, text(meeting.campus()), text(meeting.room()));
            if (!unique.add(normalized)) throw invalid("教学班存在重复分段安排");
        }
        return unique.stream().sorted(MEETING_ORDER).toList();
    }

    private String fingerprint(Request request) {
        var sections = request.classes().stream().map(section -> new Section(
                section.selectionNo(), section.classNo(), section.capacity(), section.appliedCount(),
                section.enrolledCount(), section.majorPriority(), section.teacherCodes(), section.majorCodes(),
                section.meetings(), null)).toList();
        try {
            byte[] bytes = JSON.writeValueAsBytes(List.of(request.courseName(), sections));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Cannot fingerprint teaching task", exception);
        }
    }

    private List<String> codes(List<String> values) {
        return values == null ? List.of() : values.stream().map(TeachingTaskService::upper).distinct().sorted().toList();
    }

    private static String upper(String value) {
        return value == null ? null : value.toUpperCase(Locale.ROOT);
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, message);
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(ErrorCode.CONFLICT, message);
    }

    private static BusinessException taskNotFound() {
        return new BusinessException(ErrorCode.NOT_FOUND, "教学任务不存在");
    }
}

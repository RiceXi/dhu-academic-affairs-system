package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import com.dhu.courseselection.enrollment.selection.FirstRound;
import com.dhu.courseselection.enrollment.selection.FirstRoundDirectory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@ConditionalOnProperty(name = "enrollment.first-round.enabled", havingValue = "true")
class FirstRoundDirectoryController {
    private final ObjectProvider<FirstRoundDirectory> directory;

    FirstRoundDirectoryController(ObjectProvider<FirstRoundDirectory> directory) {
        this.directory = directory;
    }

    @GetMapping("/api/v1/enrollment/first-rounds")
    public ApiResponse<List<FirstRound>> list(@RequestParam long termId,
            @RequestParam(defaultValue = "0") long after, @RequestParam(defaultValue = "20") int limit) {
        if (termId <= 0 || after < 0 || limit < 1 || limit > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "轮次查询参数不正确");
        }
        FirstRoundDirectory source = directory.getIfAvailable();
        if (source == null) throw new BusinessException(ErrorCode.ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE);
        try {
            return ApiResponse.success(source.list(termId, after, limit), TraceIdFilter.currentTraceId());
        } catch (DataAccessException ex) {
            throw new BusinessException(ErrorCode.ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE);
        }
    }
}

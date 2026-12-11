package com.dhu.courseselection.common.api;

public enum ErrorCode {
    VALIDATION_ERROR("COMMON_400", "请求参数校验失败", 400),
    UNAUTHORIZED("AUTH_401", "未认证或认证已失效", 401),
    INVALID_CREDENTIALS("AUTH_401_CREDENTIALS", "用户名或密码错误", 401),
    INVALID_REFRESH_TOKEN("AUTH_401_REFRESH", "刷新令牌无效或已过期", 401),
    FORBIDDEN("AUTH_403", "没有访问权限", 403),
    RATE_LIMITED("COMMON_429", "请求过于频繁", 429),
    IDENTITY_ROLE_INVALID("IDENTITY_ROLE_INVALID", "包含未知角色", 400),
    IDENTITY_USERNAME_CONFLICT("IDENTITY_USERNAME_CONFLICT", "用户名已存在", 409),
    IDENTITY_LAST_ADMIN("IDENTITY_LAST_ADMIN", "必须保留至少一个启用的管理员", 409),
    NOT_FOUND("COMMON_404", "请求的资源不存在", 404),
    CONFLICT("COMMON_409", "请求与当前资源状态冲突", 409),
    CATALOG_ROLLBACK_UNSUPPORTED("CATALOG_ROLLBACK_UNSUPPORTED", "课程目录批次暂不支持回滚，请通过更正批次处理", 409),
    UNSUPPORTED_MEDIA_TYPE("COMMON_415", "请求内容类型不受支持", 415),
    ENROLLMENT_FULL("ENROLLMENT_FULL", "教学班名额已满", 409),
    ENROLLMENT_ROUND_CLOSED("ENROLLMENT_ROUND_CLOSED", "当前轮次未开放或已截止", 409),
    ENROLLMENT_CONFLICT("ENROLLMENT_CONFLICT", "请求与当前选课状态或已有幂等请求冲突", 409),
    ENROLLMENT_WAITLIST_DISABLED("ENROLLMENT_WAITLIST_DISABLED", "本轮未开放候补", 409),
    ENROLLMENT_INELIGIBLE("ENROLLMENT_INELIGIBLE", "不符合本轮教学班的选课条件", 422),
    ENROLLMENT_RATE_LIMITED("ENROLLMENT_RATE_LIMITED", "请求过于频繁，请稍后重试", 429),
    ENROLLMENT_UNAVAILABLE("ENROLLMENT_UNAVAILABLE", "选课服务暂不可用，请稍后重试", 503),
    ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE("ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE", "教务资格数据暂不可用", 503),
    SCHEDULE_CONFLICTS("SCHEDULE_409_CONFLICTS", "课表存在待解决的排课冲突", 409),
    INTERNAL_ERROR("COMMON_500", "系统内部错误", 500);

    private final String code;
    private final String defaultMessage;
    private final int httpStatus;

    ErrorCode(String code, String defaultMessage, int httpStatus) {
        this.code = code;
        this.defaultMessage = defaultMessage;
        this.httpStatus = httpStatus;
    }

    public String code() {
        return code;
    }

    public String defaultMessage() {
        return defaultMessage;
    }

    public int httpStatus() {
        return httpStatus;
    }
}

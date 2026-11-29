package com.dhu.courseselection.common.api;

public record ApiResponse<T>(
        String code,
        String message,
        T data,
        String traceId
) {

    public static <T> ApiResponse<T> success(T data, String traceId) {
        return new ApiResponse<>("OK", "success", data, traceId);
    }

    public static <T> ApiResponse<T> error(ErrorCode errorCode, String message, String traceId) {
        return new ApiResponse<>(errorCode.code(), message, null, traceId);
    }
}

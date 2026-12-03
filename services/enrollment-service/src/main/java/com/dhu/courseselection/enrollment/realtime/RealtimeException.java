package com.dhu.courseselection.enrollment.realtime;

public class RealtimeException extends RuntimeException {
    private final String code;

    public RealtimeException(String code) {
        super(code);
        this.code = code;
    }

    public String code() {
        return code;
    }
}

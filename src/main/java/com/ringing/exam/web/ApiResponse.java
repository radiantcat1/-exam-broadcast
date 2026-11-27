package com.ringing.exam.web;

/** 统一响应体：前端只看 success 和 message，不用解析各种异常格式。 */
public record ApiResponse(boolean success, String message, Object data) {
    public static ApiResponse ok(Object data) { return new ApiResponse(true, "", data); }
    public static ApiResponse ok() { return new ApiResponse(true, "", null); }
    public static ApiResponse fail(String message) { return new ApiResponse(false, message, null); }
}

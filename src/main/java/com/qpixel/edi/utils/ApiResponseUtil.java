package com.qpixel.edi.utils;

import com.qpixel.edi.dto.ApiResponse;

public final class ApiResponseUtil {
    private ApiResponseUtil() {}

    public static <T> ApiResponse<T> ok() {
        return ApiResponse.success(null);
    }

    public static <T> ApiResponse<T> ok(T data) {
        return ApiResponse.success(data);
    }

    public static <T> ApiResponse<T> ok(String message, T data) {
        return ApiResponse.success(message, data);
    }

    public static <T> ApiResponse<T> error(String message) {
        return ApiResponse.error(message);
    }

    public static <T> ApiResponse<T> error(int code, String message) {
        return ApiResponse.error(code, message);
    }
}

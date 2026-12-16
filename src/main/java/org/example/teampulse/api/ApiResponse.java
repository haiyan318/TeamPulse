package org.example.teampulse.api;

import java.time.LocalDateTime;
import java.time.ZoneId;

public record ApiResponse<T>(String code, String message, T data, LocalDateTime timestamp) {
    public static <T> ApiResponse<T> of(String code, String message, T data) {
        return new ApiResponse<>(code, message, data, LocalDateTime.now(ZoneId.of("Asia/Shanghai")));
    }
}

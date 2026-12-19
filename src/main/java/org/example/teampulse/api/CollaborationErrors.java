package org.example.teampulse.api;

import org.example.teampulse.application.collaboration.CollaborationException;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestControllerAdvice(basePackages = "org.example.teampulse.api")
class CollaborationErrors {
    @ExceptionHandler(CollaborationException.class)
    ResponseEntity<ApiResponse<Object>> business(CollaborationException error) {
        int status = switch (error.code) {
            case INVALID_INPUT -> 400;
            case FORBIDDEN -> 403;
            case PROJECT_CLOSED, CONFLICT -> 409;
            case UNPROCESSABLE -> 422;
            case STORAGE_FAILED -> 503;
        };
        return ResponseEntity.status(status).body(ApiResponse.of(error.errorCode, error.getMessage(), error.detail));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, TypeMismatchException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class,
            MissingServletRequestPartException.class})
    ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.of("INVALID_INPUT", "请检查字段格式和日期", null));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ApiResponse<Void>> tooLarge() {
        return ResponseEntity.badRequest().body(ApiResponse.of("INVALID_INPUT", "上传文件超过大小限制（最大 20 MB）", null));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<ApiResponse<Void>> duplicate() {
        return ResponseEntity.status(409).body(ApiResponse.of("CONFLICT", "该记录已存在", null));
    }

    @ExceptionHandler({DataAccessException.class, CannotCreateTransactionException.class})
    ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.status(503).body(ApiResponse.of("UNAVAILABLE", "协作服务暂不可用，请稍后重试", null));
    }
}

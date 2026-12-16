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

@RestControllerAdvice(assignableTypes = {CourseController.class, GroupController.class, TaskController.class,
        TaskStatusController.class})
class CollaborationErrors {
    @ExceptionHandler(CollaborationException.class)
    ResponseEntity<ApiResponse<Void>> business(CollaborationException error) {
        int status = switch (error.code) {
            case INVALID_INPUT -> 400;
            case FORBIDDEN -> 403;
            case PROJECT_CLOSED, CONFLICT -> 409;
        };
        return ResponseEntity.status(status).body(ApiResponse.of(error.code.name(), error.getMessage(), null));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, TypeMismatchException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class})
    ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.of("INVALID_INPUT", "请检查字段格式和日期", null));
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

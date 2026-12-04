package com.apv.chronotrack.platform;

import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Map;

/** Every error of the platform panel is {message, code}, whatever the cause. */
@RestControllerAdvice(basePackageClasses = PlatformErrorAdvice.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class PlatformErrorAdvice {

    private static final Logger log = LoggerFactory.getLogger(PlatformErrorAdvice.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, String>> api(ApiException e) {
        return answer(e.getStatus(), e.getCode(), e.getMessage());
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<Map<String, String>> notFound(ResourceNotFoundException e) {
        return answer(HttpStatus.NOT_FOUND, "NOT_FOUND", e.getMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class,
            MethodArgumentNotValidException.class, MethodArgumentTypeMismatchException.class,
            HandlerMethodValidationException.class, ServletRequestBindingException.class})
    public ResponseEntity<Map<String, String>> badRequest() {
        return answer(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "The request is not valid.");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> unexpected(Exception e) {
        log.error("Unexpected error in the platform panel: {}", e.getMessage(), e);
        return answer(HttpStatus.INTERNAL_SERVER_ERROR, "UNEXPECTED", "An unexpected error has occurred. Please try again.");
    }

    private static ResponseEntity<Map<String, String>> answer(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message, "code", code));
    }
}

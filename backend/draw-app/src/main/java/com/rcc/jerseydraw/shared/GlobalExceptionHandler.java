package com.rcc.jerseydraw.shared;

import com.rcc.draw.draw.domain.DrawTransitionException;
import com.rcc.draw.draw.domain.DrawValidationException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.time.Instant;

/**
 * Translates exceptions into the contract's error shape.
 *
 * Domain exceptions from the frozen core are mapped here rather than caught and rewrapped at every
 * call site, so `DrawValidationException` keeps carrying its rule id (`V-2`) all the way out to the
 * admin screen that needs to highlight the failing row.
 *
 * Messages are never taken from database or framework exceptions. A constraint violation message can
 * name a column or an index, and `uq_draw_allocations_draw_colour` in an error body would tell a
 * curious team something about the shape of a draw they are not entitled to know.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    public record ApiErrorResponse(String code, String message, Instant timestamp, String path) {
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiErrorResponse> handleApi(ApiException exception, HttpServletRequest request) {
        return build(exception.status(), exception.code(), exception.getMessage(), request);
    }

    @ExceptionHandler(DrawValidationException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(
            DrawValidationException exception, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, "VALIDATION_FAILED",
                exception.ruleId() + ": " + exception.getMessage(), request);
    }

    @ExceptionHandler(DrawTransitionException.class)
    public ResponseEntity<ApiErrorResponse> handleTransition(
            DrawTransitionException exception, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, "ILLEGAL_DRAW_STATE", exception.getMessage(), request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleBeanValidation(
            MethodArgumentNotValidException exception, HttpServletRequest request) {
        String detail = exception.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(error -> error.getField() + " " + error.getDefaultMessage())
                .orElse("Request body is invalid.");
        return build(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", detail, request);
    }

    /**
     * A unique-constraint breach here means the application tried to write a second allocation for a
     * batch or colour. The database stopped it, which is exactly what those indexes are for, but it
     * also means something upstream is wrong — so it is logged loudly and reported blandly.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleIntegrity(
            DataIntegrityViolationException exception, HttpServletRequest request) {
        log.error("Database integrity constraint rejected a write on {}", request.getRequestURI(), exception);
        return build(HttpStatus.CONFLICT, "INTEGRITY_VIOLATION",
                "The database rejected this operation because it would break an integrity rule.", request);
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ApiErrorResponse> handleOptimisticLock(
            OptimisticLockingFailureException exception, HttpServletRequest request) {
        log.warn("Concurrent modification on {}", request.getRequestURI(), exception);
        return build(HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION",
                "Someone else changed this at the same time. Reload and try again.", request);
    }

    /**
     * An unmapped path is a 404, not an internal fault.
     *
     * Without this the catch-all below turns every mistyped or probed URL into a 500 and logs it at error
     * level — which both misreports the problem and buries real faults in noise from anyone scanning for
     * an endpoint that does not exist.
     */
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ApiErrorResponse> handleNoHandler(
            Exception exception, HttpServletRequest request) {
        return build(HttpStatus.NOT_FOUND, "NOT_FOUND", "No such endpoint.", request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> handleWrongMethod(
            HttpRequestMethodNotSupportedException exception, HttpServletRequest request) {
        return build(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED",
                "That method is not supported on this endpoint.", request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(Exception exception, HttpServletRequest request) {
        log.error("Unhandled exception on {}", request.getRequestURI(), exception);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "Something went wrong. The problem has been logged.", request);
    }

    private ResponseEntity<ApiErrorResponse> build(
            HttpStatus status, String code, String message, HttpServletRequest request) {
        return ResponseEntity.status(status)
                .body(new ApiErrorResponse(code, message, Instant.now(), request.getRequestURI()));
    }
}

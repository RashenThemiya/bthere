package com.jobhub.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public ProblemDetail handleConstraintConflict(org.springframework.dao.DataIntegrityViolationException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "A conflicting record already exists or a referenced record is still in use; reload before retrying");
        problem.setTitle("Record conflict");
        return problem;
    }
    @ExceptionHandler(PaymentUnavailableException.class)
    public ProblemDetail handlePaymentUnavailable(PaymentUnavailableException exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, exception.getMessage());
    }

    @ExceptionHandler(CustomerEligibilityException.class)
    public ProblemDetail handleCustomerEligibility(CustomerEligibilityException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, exception.getMessage());
        problem.setTitle("Customer eligibility requirements not satisfied");
        problem.setProperty("eligibility", exception.getEligibility());
        return problem;
    }

    @ExceptionHandler(org.springframework.dao.OptimisticLockingFailureException.class)
    public ProblemDetail handleConcurrentEdit(org.springframework.dao.OptimisticLockingFailureException exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "The record changed; reload it before retrying");
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ProblemDetail handleNotFound(ResourceNotFoundException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.NOT_FOUND,
                exception.getMessage()
        );
        problem.setTitle("Resource not found");
        code(problem, exception.getCode());
        return problem;
    }

    @ExceptionHandler(TooManyRequestsException.class)
    public ResponseEntity<ProblemDetail> handleTooManyRequests(TooManyRequestsException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.TOO_MANY_REQUESTS,
                exception.getMessage()
        );
        problem.setTitle("Too many requests");
        problem.setProperty("retryAfterSeconds", exception.getRetryAfterSeconds());
        code(problem, exception.getCode());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER,
                        Long.toString(exception.getRetryAfterSeconds()))
                .body(problem);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleInvalidArgument(IllegalArgumentException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST,
                exception.getMessage()
        );
        problem.setTitle("Invalid request value");
        if (exception instanceof InvalidInputException coded) code(problem, coded.getCode());
        if (exception instanceof InvalidFieldsException fields) problem.setProperty("errors", new LinkedHashMap<>(fields.getErrors()));
        return problem;
    }

    @ExceptionHandler(InsufficientWalletFundsException.class)
    public ProblemDetail handleInsufficientWalletFunds(InsufficientWalletFundsException exception) {
        var problem=ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,exception.getMessage());
        problem.setTitle("Insufficient wallet balance");problem.setProperty("code","INSUFFICIENT_WALLET_FUNDS");
        problem.setProperty("currencyCode",exception.getCurrencyCode());problem.setProperty("requiredAmount",exception.getRequiredAmount());
        problem.setProperty("availableAmount",exception.getAvailableAmount());problem.setProperty("shortfall",exception.getShortfall());
        return problem;
    }

    @ExceptionHandler(AccountDeletionBlockedException.class)
    public ProblemDetail handleDeletionBlocked(AccountDeletionBlockedException exception) {
        ProblemDetail problem = handleConflict(exception);
        problem.setProperty("blockers", exception.getBlockers());
        return problem;
    }

    @ExceptionHandler(ConflictException.class)
    public ProblemDetail handleConflict(ConflictException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT,
                exception.getMessage()
        );
        problem.setTitle("Resource conflict");
        code(problem, exception.getCode());
        if (exception instanceof DetailedConflictException detailed) detailed.getDetails().forEach(problem::setProperty);
        return problem;
    }

    @ExceptionHandler(UnauthorizedException.class)
    public ProblemDetail handleUnauthorized(UnauthorizedException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.UNAUTHORIZED,
                exception.getMessage()
        );
        problem.setTitle("Authentication failed");
        code(problem, exception.getCode());
        return problem;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST,
                "The request contains invalid fields"
        );
        problem.setTitle("Validation failed");
        problem.setProperty("code", "VALIDATION_FAILED");

        Map<String, String> errors = new LinkedHashMap<>();
        exception.getBindingResult().getFieldErrors().forEach(error ->
                errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        problem.setProperty("errors", errors);
        return problem;
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ProblemDetail handleMaxUploadSize(MaxUploadSizeExceededException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.PAYLOAD_TOO_LARGE,
                "File must not exceed 10 MiB (10485760 bytes)"
        );
        problem.setTitle("Uploaded file is too large");
        problem.setProperty("code", "FILE_TOO_LARGE");
        return problem;
    }

    @ExceptionHandler(ApiException.class)
    public ProblemDetail handleApi(ApiException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(exception.getStatus(), exception.getMessage());
        problem.setTitle(exception.getStatus().getReasonPhrase());
        code(problem, exception.getCode());
        return problem;
    }

    private static void code(ProblemDetail problem, String code) {
        if (code != null) problem.setProperty("code", code);
    }
}

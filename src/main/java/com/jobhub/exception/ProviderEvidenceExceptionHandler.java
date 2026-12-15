package com.jobhub.exception;

import com.jobhub.controller.provider.ProviderEvidenceRevisionController;
import com.jobhub.controller.admin.AdminProviderEvidenceRevisionController;
import org.springframework.core.annotation.Order;
import org.springframework.core.Ordered;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes={ProviderEvidenceRevisionController.class,AdminProviderEvidenceRevisionController.class})
public class ProviderEvidenceExceptionHandler {
    @ExceptionHandler(ConcurrencyFailureException.class)
    public ResponseEntity<ProblemDetail> retry(ConcurrencyFailureException exception) {
        var problem=ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,"Concurrent evidence update; read history and retry the same request");
        problem.setTitle("Evidence temporarily unavailable"); problem.setProperty("code","EVIDENCE_RETRYABLE"); problem.setProperty("retryAfterSeconds",1);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER,"1").body(problem);
    }
}

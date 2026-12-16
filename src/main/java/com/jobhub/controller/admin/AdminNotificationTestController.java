package com.jobhub.controller.admin;

import com.jobhub.service.engagement.BusinessNotices;
import com.jobhub.exception.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.*;

/** Disabled by default; an explicit deployment allowlist prevents accidental tests against real users. */
@RestController @RequiredArgsConstructor @PreAuthorize("hasRole('SUPER_ADMIN')")
@RequestMapping("/api/v1/admin/notifications/test")
public class AdminNotificationTestController {
    private final BusinessNotices notices;
    @Value("${notifications.test.allowed-user-ids:}") private String allowed;
    public record TestNotice(@NotNull @Positive Long userId) {}
    @PostMapping
    public Map<String,String> test(@Valid @RequestBody TestNotice input,@RequestHeader("Idempotency-Key") String key) {
        if(!key.matches("[A-Za-z0-9_-]{8,100}"))throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY","Use a stable 8-100 character key");
        if(!Arrays.asList(allowed.split(",")).contains(input.userId().toString()))
            throw new ApiException(HttpStatus.FORBIDDEN,"TEST_RECIPIENT_NOT_ALLOWED","Only deployment-allowlisted test accounts may receive tests");
        notices.account(input.userId(),"QA_TEST","USER",input.userId(),"qa:"+key,Map.of());
        return Map.of("status","QUEUED");
    }
}

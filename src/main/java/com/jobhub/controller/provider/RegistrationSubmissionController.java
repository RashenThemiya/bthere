package com.jobhub.controller.provider;

import com.jobhub.dto.provider.RegistrationSubmissionApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.provider.RegistrationSubmissionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/v2/providers/me/service-registration-submissions")
@PreAuthorize("hasRole('SERVICE_PROVIDER')")
public class RegistrationSubmissionController {
    private final RegistrationSubmissionService service;
    @PostMapping
    public Session begin(@AuthenticationPrincipal AuthenticatedUser user,
                         @RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Begin body) {
        return service.begin(user.id(),key,body);
    }
    @GetMapping("/by-key")
    public Session byKey(@AuthenticationPrincipal AuthenticatedUser user,@RequestHeader("Idempotency-Key") String key) {
        return service.byKey(user.id(),key);
    }
    @GetMapping("/{submissionId}")
    public Session get(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable String submissionId) {
        return service.get(user.id(),submissionId);
    }
    @PostMapping(value="/{submissionId}/uploads",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Upload upload(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable String submissionId,
                         @RequestParam String clientFileId,@RequestPart("file") MultipartFile file) {
        return service.upload(user.id(),submissionId,clientFileId,file);
    }
    @PostMapping("/{submissionId}/submit")
    public Receipt submit(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable String submissionId,
                          @Valid @RequestBody Submit body) {
        return service.submit(user.id(),submissionId,body);
    }
}

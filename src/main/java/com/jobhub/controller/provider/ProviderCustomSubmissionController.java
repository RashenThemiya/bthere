package com.jobhub.controller.provider;

import com.jobhub.dto.provider.ProviderCustomSubmissionRequest;
import com.jobhub.dto.provider.ProviderCustomSubmissionResponse;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.provider.ServiceCustomFieldService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/providers/me/services/{assignmentId}/submissions")
@PreAuthorize("hasRole('SERVICE_PROVIDER')")
public class ProviderCustomSubmissionController {
    private final ServiceCustomFieldService service;

    /** The body is unchanged; the ETag header carries the submission revision for If-Match on PUT. */
    @GetMapping
    public ResponseEntity<List<ProviderCustomSubmissionResponse>> get(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long assignmentId) {
        return withRevision(service.getSubmissionState(user.id(), assignmentId));
    }

    /** If-Match is optional for now; when sent and stale, a PUT that changes anything gets 412. */
    @PutMapping
    public ResponseEntity<List<ProviderCustomSubmissionResponse>> save(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long assignmentId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody ProviderCustomSubmissionRequest request) {
        return withRevision(service.saveSubmissions(user.id(), assignmentId, request, revision(ifMatch)));
    }

    static Long revision(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank() || "*".equals(ifMatch.trim())) return null;
        String value = ifMatch.trim();
        if (value.startsWith("W/")) value = value.substring(2);
        value = value.replace("\"", "");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("If-Match must be the ETag returned by the submissions GET or PUT");
        }
    }

    private static ResponseEntity<List<ProviderCustomSubmissionResponse>> withRevision(
            ServiceCustomFieldService.SubmissionState state) {
        return ResponseEntity.ok().eTag("\"" + state.revision() + "\"").body(state.submissions());
    }
}

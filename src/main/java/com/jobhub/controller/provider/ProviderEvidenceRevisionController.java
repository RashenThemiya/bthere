package com.jobhub.controller.provider;
import com.jobhub.dto.provider.ProviderEvidenceApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.provider.ProviderEvidenceRevisionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor @PreAuthorize("hasRole('SERVICE_PROVIDER')")
@RequestMapping("/api/v2/providers/me/evidence")
public class ProviderEvidenceRevisionController {
    private final ProviderEvidenceRevisionService service;
    private final com.jobhub.service.provider.ProviderEvidenceUploadService uploads;
    @PostMapping(value="/uploads",consumes="multipart/form-data")
    public com.jobhub.dto.upload.FileUploadResponse upload(@AuthenticationPrincipal AuthenticatedUser user,@RequestParam String clientFileId,
                                                           @RequestPart("file") org.springframework.web.multipart.MultipartFile file) { return uploads.upload(user.id(),clientFileId,file); }
    @GetMapping("/{kind}/{targetId}")
    public ResponseEntity<History> history(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable String kind,@PathVariable Long targetId) {
        var history=service.history(user.id(),kind,targetId); return ResponseEntity.ok().eTag(history.effectiveHash()).body(history);
    }
    @PostMapping("/{kind}/{targetId}/revisions")
    public Revision submit(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable String kind,@PathVariable Long targetId,
                           @RequestHeader("Idempotency-Key") String key,@RequestHeader("If-Match") String expected,@Valid @RequestBody Change body) {
        return service.submit(user.id(),kind,targetId,key,expected,body);
    }
    @GetMapping("/revisions/{revisionId}")
    public Revision get(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable String revisionId) { return service.get(user.id(),revisionId); }
}

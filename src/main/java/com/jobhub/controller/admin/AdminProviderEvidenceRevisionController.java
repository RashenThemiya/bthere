package com.jobhub.controller.admin;
import com.jobhub.dto.provider.ProviderEvidenceApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.provider.ProviderEvidenceRevisionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor @PreAuthorize("hasAnyRole('SUPER_ADMIN','VERIFICATION_ADMIN')")
@RequestMapping("/api/v2/admin/provider-evidence-revisions")
public class AdminProviderEvidenceRevisionController {
    private final ProviderEvidenceRevisionService service;
    @GetMapping public Page<Revision> queue(@RequestParam(defaultValue="PENDING") String state,@PageableDefault(size=20) Pageable page) { return service.queue(state,page); }
    @GetMapping("/{revisionId}") public Revision get(@PathVariable String revisionId) { return service.reviewerGet(revisionId); }
    @PostMapping("/{revisionId}/review") public Revision review(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable String revisionId,@Valid @RequestBody Decision body) { return service.review(user.id(),revisionId,body); }
}

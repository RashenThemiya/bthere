package com.jobhub.controller.admin;

import com.jobhub.dto.support.SupportApi.AdminLegalDocument;
import com.jobhub.dto.support.SupportApi.LegalWrite;
import com.jobhub.service.support.LegalDocumentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/** Privacy Policy / Terms versions: create DRAFT, edit DRAFT, publish (immutable), archive. */
@RestController
@RequiredArgsConstructor
@Validated
@RequestMapping("/api/v1/admin/legal-documents")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
public class AdminLegalDocumentController {
    private final LegalDocumentService documents;

    @GetMapping
    public Page<AdminLegalDocument> list(@RequestParam(required = false) String type, @RequestParam(required = false) String status,
                                         @RequestParam(required = false) Long marketId,
                                         @RequestParam(defaultValue = "0") @Min(0) int page,
                                         @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return documents.list(type, status, marketId, page, size);
    }

    @GetMapping("/{documentId}")
    public AdminLegalDocument get(@PathVariable Long documentId) {
        return documents.get(documentId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AdminLegalDocument create(@Valid @RequestBody LegalWrite in) {
        return documents.create(in);
    }

    @PutMapping("/{documentId}")
    public AdminLegalDocument update(@PathVariable Long documentId, @Valid @RequestBody LegalWrite in) {
        return documents.update(documentId, in);
    }

    @PostMapping("/{documentId}/publish")
    public AdminLegalDocument publish(@PathVariable Long documentId) {
        return documents.publish(documentId);
    }

    @PostMapping("/{documentId}/archive")
    public AdminLegalDocument archive(@PathVariable Long documentId) {
        return documents.archive(documentId);
    }
}

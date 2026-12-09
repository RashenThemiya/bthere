package com.jobhub.controller.admin;

import com.jobhub.dto.customer.PaymasterApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.finance.PaymasterService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;

/** Paymaster bank files from selected withdrawals. See docs/PAYMASTER_API.md. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/paymaster")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','FINANCE_ADMIN')")
public class AdminPaymasterController {
    private final PaymasterService paymaster;

    /** Read-only: runs every check on the selection and shows how it would be split into files. */
    @PostMapping("/preview")
    public Preview preview(@RequestBody Selection selection) {
        return paymaster.preview(selection);
    }

    @PostMapping("/exports")
    @ResponseStatus(HttpStatus.CREATED)
    public ExportView generate(@AuthenticationPrincipal AuthenticatedUser user, @RequestBody Selection selection) {
        return paymaster.generate(user.id(), selection);
    }

    @GetMapping("/exports")
    public Page<ExportView> exports(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return paymaster.exports(page, size);
    }

    @GetMapping("/files/{fileId}")
    public FileDetail file(@PathVariable Long fileId) {
        return paymaster.file(fileId);
    }

    /** POST because it is audited and, with markProcessing=true, moves a GENERATED file to PAYMENT_PROCESSING. */
    @PostMapping("/files/{fileId}/download")
    public ResponseEntity<byte[]> download(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long fileId,
                                           @RequestParam(defaultValue = "false") boolean markProcessing) {
        var d = paymaster.download(user.id(), fileId, markProcessing);
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_PLAIN)
                .contentLength(d.content().length)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(d.fileName(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, HttpHeaders.CONTENT_DISPOSITION + ", X-Content-SHA256")
                .header("X-Content-SHA256", d.sha256())
                .body(d.content());
    }

    @PostMapping("/files/{fileId}/processing")
    public FileView processing(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long fileId) {
        return paymaster.markProcessing(user.id(), fileId);
    }

    @PostMapping("/files/{fileId}/cancel")
    public FileView cancel(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long fileId) {
        return paymaster.cancel(user.id(), fileId);
    }

    @PostMapping("/files/{fileId}/paid")
    public FilePaidResult paid(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long fileId,
                               @RequestBody MarkFilePaid input) {
        return paymaster.markFilePaid(user.id(), fileId, input);
    }
}

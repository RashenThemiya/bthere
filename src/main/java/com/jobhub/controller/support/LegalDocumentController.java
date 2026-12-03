package com.jobhub.controller.support;

import com.jobhub.dto.support.SupportApi.LegalDocuments;
import com.jobhub.service.support.LegalDocumentService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Public (no token needed): the Privacy Policy / Terms versions in effect. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/legal-documents")
public class LegalDocumentController {
    private final LegalDocumentService documents;

    @GetMapping("/current")
    public LegalDocuments current(@RequestParam(required = false) String type,
                                  @RequestParam(required = false) String audience,
                                  @RequestParam(required = false) Long marketId,
                                  @RequestParam(required = false) String lang) {
        return documents.current(type, audience, marketId, lang);
    }
}

package com.jobhub.service.support;

import com.jobhub.dto.support.SupportApi.AdminLegalDocument;
import com.jobhub.dto.support.SupportApi.LegalDocuments;
import com.jobhub.dto.support.SupportApi.LegalWrite;
import com.jobhub.entity.market.Market;
import com.jobhub.entity.support.LegalDocument;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidInputException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.support.LegalDocumentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

/** Versioned Privacy Policy / Terms. Public read of the versions in effect; admin draft → publish → archive. */
@Service
@RequiredArgsConstructor
public class LegalDocumentService {
    public static final List<String> TYPES = List.of("PRIVACY_POLICY", "TERMS_OF_SERVICE");

    private final LegalDocumentRepository documents;
    private final MarketRepository markets;

    /**
     * For each type, the version in effect today (market-local date when a market is given, else UTC). Preference:
     * requested language over English, market-specific over global, audience-specific over ALL, then the latest
     * effective date. A type with no published version in effect is omitted.
     */
    @Transactional(readOnly = true)
    public LegalDocuments current(String type, String audience, Long marketId, String lang) {
        String t = type == null || type.isBlank() ? null : type.trim().toUpperCase(Locale.ROOT);
        if (t != null && !TYPES.contains(t)) throw new InvalidInputException("type must be PRIVACY_POLICY or TERMS_OF_SERVICE", "INVALID_TYPE");
        String a = audience == null || audience.isBlank() ? SupportAudience.ALL : audience.trim().toUpperCase(Locale.ROOT);
        if (!List.of(SupportAudience.ALL, SupportAudience.CUSTOMER, SupportAudience.PROVIDER).contains(a)) {
            throw new InvalidInputException("audience must be ALL, CUSTOMER or SERVICE_PROVIDER", "INVALID_AUDIENCE");
        }
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (marketId != null) {
            Market m = markets.findById(marketId).orElseThrow(() -> new ResourceNotFoundException("Market not found", "MARKET_NOT_FOUND"));
            today = LocalDate.now(zone(m.getTimezone()));
        }
        String language = SupportAudience.language(lang);
        if (language == null) language = HelpCenterService.DEFAULT_LANGUAGE;
        final String requested = language;
        List<String> audiences = SupportAudience.ALL.equals(a) ? List.of(a) : List.of(a, SupportAudience.ALL);
        List<LegalDocument> candidates = documents.findEffective(today, audiences,
                new ArrayList<>(new LinkedHashSet<>(List.of(requested, HelpCenterService.DEFAULT_LANGUAGE))), marketId);
        Comparator<LegalDocument> best = Comparator
                .comparing((LegalDocument d) -> requested.equals(d.getLanguage()))
                .thenComparing(d -> d.getMarketId() != null)
                .thenComparing(d -> !SupportAudience.ALL.equals(d.getAudience()))
                .thenComparing(LegalDocument::getEffectiveDate)
                .thenComparing(LegalDocument::getPublishedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(LegalDocument::getDocumentId);
        List<com.jobhub.dto.support.SupportApi.LegalDocument> out = new ArrayList<>();
        for (String type1 : TYPES) {
            if (t != null && !t.equals(type1)) continue;
            candidates.stream().filter(d -> type1.equals(d.getType())).max(best).ifPresent(d -> out.add(
                    new com.jobhub.dto.support.SupportApi.LegalDocument(d.getDocumentId(), d.getType(), d.getAudience(),
                            d.getMarketId(), d.getLanguage(), d.getVersion(), d.getTitle(), d.getUrl(), d.getContent(),
                            d.getEffectiveDate(), instant(d.getPublishedAt()))));
        }
        return new LegalDocuments(out);
    }

    // ---- admin ----

    @Transactional(readOnly = true)
    public Page<AdminLegalDocument> list(String type, String status, Long marketId, int page, int size) {
        return documents.search(upper(type), upper(status), marketId, PageRequest.of(page, size)).map(LegalDocumentService::admin);
    }

    @Transactional(readOnly = true)
    public AdminLegalDocument get(Long id) {
        return admin(document(id));
    }

    @Transactional
    public AdminLegalDocument create(LegalWrite in) {
        LegalDocument d = new LegalDocument();
        d.setStatus("DRAFT");
        return admin(documents.save(apply(d, in)));
    }

    @Transactional
    public AdminLegalDocument update(Long id, LegalWrite in) {
        LegalDocument d = document(id);
        if (!"DRAFT".equals(d.getStatus())) {
            throw new ConflictException("Only a DRAFT can be edited; create a new version instead", "LEGAL_DOCUMENT_NOT_EDITABLE");
        }
        return admin(documents.save(apply(d, in)));
    }

    @Transactional
    public AdminLegalDocument publish(Long id) {
        LegalDocument d = document(id);
        if (!"DRAFT".equals(d.getStatus())) throw new ConflictException("Only a DRAFT can be published", "LEGAL_DOCUMENT_NOT_DRAFT");
        d.setStatus("PUBLISHED");
        d.setPublishedAt(LocalDateTime.now());
        return admin(documents.save(d));
    }

    @Transactional
    public AdminLegalDocument archive(Long id) {
        LegalDocument d = document(id);
        d.setStatus("ARCHIVED");
        return admin(documents.save(d));
    }

    private LegalDocument apply(LegalDocument d, LegalWrite in) {
        if (in.marketId() != null && !markets.existsById(in.marketId())) {
            throw new ResourceNotFoundException("Market not found", "MARKET_NOT_FOUND");
        }
        String url = blankToNull(in.url());
        String content = blankToNull(in.content());
        if (url == null && content == null) {
            throw new InvalidInputException("Provide a URL, content, or both", "LEGAL_CONTENT_REQUIRED");
        }
        String language = SupportAudience.language(in.language());
        String version = in.version().trim();
        boolean changedKey = d.getDocumentId() == null || !version.equals(d.getVersion()) || !in.type().equals(d.getType())
                || !in.audience().equals(d.getAudience()) || !language.equals(d.getLanguage());
        if (changedKey && documents.existsByTypeAndAudienceAndLanguageAndVersionAndStatusIn(in.type(), in.audience(), language,
                version, List.of("DRAFT", "PUBLISHED"))) {
            throw new ConflictException("This version already exists", "LEGAL_DOCUMENT_VERSION_EXISTS");
        }
        d.setType(in.type());
        d.setAudience(in.audience());
        d.setMarketId(in.marketId());
        d.setLanguage(language);
        d.setVersion(version);
        d.setTitle(in.title().trim());
        d.setUrl(url);
        d.setContent(content);
        d.setEffectiveDate(in.effectiveDate());
        return d;
    }

    private LegalDocument document(Long id) {
        return documents.findById(id).orElseThrow(() -> new ResourceNotFoundException("Legal document not found", "LEGAL_DOCUMENT_NOT_FOUND"));
    }

    private static AdminLegalDocument admin(LegalDocument d) {
        return new AdminLegalDocument(d.getDocumentId(), d.getType(), d.getAudience(), d.getMarketId(), d.getLanguage(),
                d.getVersion(), d.getTitle(), d.getUrl(), d.getContent(), d.getEffectiveDate(), d.getStatus(),
                instant(d.getPublishedAt()), instant(d.getUpdatedAt()));
    }

    private static ZoneId zone(String id) {
        try {
            return id == null ? ZoneOffset.UTC : ZoneId.of(id);
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }

    private static Instant instant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZoneId.systemDefault()).toInstant();
    }

    private static String upper(String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}

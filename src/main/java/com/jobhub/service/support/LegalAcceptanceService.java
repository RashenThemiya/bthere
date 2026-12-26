package com.jobhub.service.support;

import com.jobhub.dto.support.SupportApi.LegalAccept;
import com.jobhub.dto.support.SupportApi.LegalAcceptanceStatus;
import com.jobhub.dto.support.SupportApi.LegalDocument;
import com.jobhub.dto.support.SupportApi.LegalRequirement;
import com.jobhub.entity.support.LegalAcceptance;
import com.jobhub.exception.ConflictException;
import com.jobhub.repository.support.LegalAcceptanceRepository;
import com.jobhub.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Records which Privacy Policy / Terms versions a customer or provider accepted. Only a version currently in effect for
 * the caller's app can be accepted, so the app always shows and accepts the text the server would serve.
 */
@Service
@RequiredArgsConstructor
public class LegalAcceptanceService {
    private final LegalDocumentService documents;
    private final LegalAcceptanceRepository acceptances;

    @Transactional(readOnly = true)
    public LegalAcceptanceStatus status(AuthenticatedUser user, String audienceParam, Long marketId, String lang) {
        String audience = SupportAudience.resolve(user.roles(), audienceParam);
        return status(user.id(), audience, marketId, current(audience, marketId, lang));
    }

    /** Idempotent: an already accepted version keeps its original acceptance time. */
    @Transactional
    public LegalAcceptanceStatus accept(AuthenticatedUser user, LegalAccept in, String ip, String userAgent) {
        String audience = SupportAudience.resolve(user.roles(), in.audience());
        List<LegalDocument> current = current(audience, in.marketId(), in.lang());
        Map<Long, LegalDocument> byId = current.stream().collect(Collectors.toMap(LegalDocument::documentId, Function.identity()));
        Set<Long> requested = new LinkedHashSet<>(in.documentIds());
        for (Long id : requested) {
            if (!byId.containsKey(id)) {
                throw new ConflictException("This document version is not the one in effect; reload the current documents",
                        "LEGAL_DOCUMENT_NOT_CURRENT");
            }
        }
        Set<Long> already = acceptances.findByUserIdAndDocumentIdIn(user.id(), requested).stream()
                .map(LegalAcceptance::getDocumentId).collect(Collectors.toSet());
        for (Long id : requested) {
            if (already.contains(id)) continue;
            LegalDocument d = byId.get(id);
            LegalAcceptance a = new LegalAcceptance();
            a.setUserId(user.id());
            a.setDocumentId(id);
            a.setType(d.type());
            a.setVersion(d.version());
            a.setAudience(audience);
            a.setIpAddress(truncate(ip, 45));
            a.setUserAgent(truncate(userAgent, 255));
            acceptances.save(a);
        }
        acceptances.flush();
        return status(user.id(), audience, in.marketId(), current);
    }

    private List<LegalDocument> current(String audience, Long marketId, String lang) {
        return documents.current(null, audience, marketId, lang).documents();
    }

    private LegalAcceptanceStatus status(Long userId, String audience, Long marketId, List<LegalDocument> current) {
        Map<Long, LegalAcceptance> accepted = current.isEmpty() ? Map.of()
                : acceptances.findByUserIdAndDocumentIdIn(userId, current.stream().map(LegalDocument::documentId).toList())
                .stream().collect(Collectors.toMap(LegalAcceptance::getDocumentId, Function.identity(), (a, b) -> a));
        List<LegalRequirement> out = current.stream().map(d -> {
            LegalAcceptance a = accepted.get(d.documentId());
            return new LegalRequirement(d, a != null, a == null ? null : instant(a));
        }).toList();
        return new LegalAcceptanceStatus(audience, marketId, out.stream().allMatch(LegalRequirement::accepted), out);
    }

    private static Instant instant(LegalAcceptance a) {
        return a.getCreatedAt() == null ? null : a.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant();
    }

    private static String truncate(String value, int max) {
        if (value == null || value.isBlank()) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}

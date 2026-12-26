package com.jobhub.service.support;

import com.jobhub.dto.support.SupportApi.LegalAccept;
import com.jobhub.dto.support.SupportApi.LegalAcceptanceStatus;
import com.jobhub.dto.support.SupportApi.LegalDocument;
import com.jobhub.dto.support.SupportApi.LegalDocuments;
import com.jobhub.entity.support.LegalAcceptance;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidInputException;
import com.jobhub.repository.support.LegalAcceptanceRepository;
import com.jobhub.security.AuthenticatedUser;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LegalAcceptanceServiceTest {
    LegalDocumentService documents = mock(LegalDocumentService.class);
    LegalAcceptanceRepository acceptances = mock(LegalAcceptanceRepository.class);
    LegalAcceptanceService service = new LegalAcceptanceService(documents, acceptances);

    AuthenticatedUser customer = new AuthenticatedUser(7L, "c", null, "ACTIVE", List.of("CUSTOMER"));
    AuthenticatedUser provider = new AuthenticatedUser(8L, "p", null, "ACTIVE", List.of("SERVICE_PROVIDER"));
    LegalDocument privacy = doc(1L, "PRIVACY_POLICY", "2026-12-25");
    LegalDocument terms = doc(2L, "TERMS_OF_SERVICE", "2026-12-26");

    private static LegalDocument doc(Long id, String type, String version) {
        return new LegalDocument(id, type, "ALL", null, "en", version, type, "https://bthere.online/x", "text",
                LocalDate.of(2026, 12, 25), null);
    }

    private static LegalAcceptance accepted(Long userId, Long documentId) {
        LegalAcceptance a = new LegalAcceptance();
        a.setUserId(userId); a.setDocumentId(documentId); a.setCreatedAt(LocalDateTime.of(2026, 12, 20, 10, 0));
        return a;
    }

    @Test
    void statusUsesCallerAppAndReportsMissingAcceptance() {
        when(documents.current(null, "CUSTOMER", null, null)).thenReturn(new LegalDocuments(List.of(privacy, terms)));
        when(acceptances.findByUserIdAndDocumentIdIn(eq(7L), anyCollection())).thenReturn(List.of(accepted(7L, 1L)));

        LegalAcceptanceStatus s = service.status(customer, null, null, null);

        assertThat(s.audience()).isEqualTo("CUSTOMER");
        assertThat(s.allAccepted()).isFalse();
        assertThat(s.documents()).extracting(r -> r.accepted()).containsExactly(true, false);
        assertThat(s.documents().get(0).acceptedAt()).isNotNull();
        assertThat(s.documents().get(1).acceptedAt()).isNull();
    }

    @Test
    void providerGetsProviderAudienceAndNothingPublishedMeansAllAccepted() {
        when(documents.current(null, "SERVICE_PROVIDER", null, null)).thenReturn(new LegalDocuments(List.of()));

        LegalAcceptanceStatus s = service.status(provider, null, null, null);

        assertThat(s.audience()).isEqualTo("SERVICE_PROVIDER");
        assertThat(s.allAccepted()).isTrue();
        assertThat(s.documents()).isEmpty();
        verifyNoInteractions(acceptances);
    }

    @Test
    void acceptRecordsVersionAuditAndIsIdempotent() {
        when(documents.current(null, "CUSTOMER", null, null)).thenReturn(new LegalDocuments(List.of(privacy, terms)));
        when(acceptances.findByUserIdAndDocumentIdIn(eq(7L), anyCollection()))
                .thenReturn(List.of(accepted(7L, 1L)))
                .thenReturn(List.of(accepted(7L, 1L), accepted(7L, 2L)));

        LegalAcceptanceStatus s = service.accept(customer, new LegalAccept(List.of(1L, 2L, 2L), null, null, null),
                "203.0.113.9", "BthereCustomer/1.0");

        ArgumentCaptor<LegalAcceptance> saved = ArgumentCaptor.forClass(LegalAcceptance.class);
        verify(acceptances, times(1)).save(saved.capture());
        assertThat(saved.getValue().getDocumentId()).isEqualTo(2L);
        assertThat(saved.getValue().getType()).isEqualTo("TERMS_OF_SERVICE");
        assertThat(saved.getValue().getVersion()).isEqualTo("2026-12-26");
        assertThat(saved.getValue().getAudience()).isEqualTo("CUSTOMER");
        assertThat(saved.getValue().getIpAddress()).isEqualTo("203.0.113.9");
        assertThat(s.allAccepted()).isTrue();
    }

    @Test
    void acceptingAVersionNotInEffectIsRejectedAndNothingSaved() {
        when(documents.current(null, "CUSTOMER", null, null)).thenReturn(new LegalDocuments(List.of(privacy, terms)));

        assertThatThrownBy(() -> service.accept(customer, new LegalAccept(List.of(1L, 99L), null, null, null), null, null))
                .isInstanceOf(ConflictException.class).hasMessageContaining("not the one in effect");
        verify(acceptances, never()).save(any());
    }

    @Test
    void customerCannotAcceptAsProvider() {
        assertThatThrownBy(() -> service.accept(customer,
                new LegalAccept(List.of(1L), "SERVICE_PROVIDER", null, null), null, null))
                .isInstanceOf(InvalidInputException.class);
        verifyNoInteractions(acceptances);
    }
}

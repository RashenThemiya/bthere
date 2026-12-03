package com.jobhub.service.support;

import com.jobhub.dto.support.SupportApi.LegalWrite;
import com.jobhub.entity.market.Market;
import com.jobhub.entity.support.HelpFaq;
import com.jobhub.entity.support.LegalDocument;
import com.jobhub.exception.ConflictException;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.support.HelpFaqRepository;
import com.jobhub.repository.support.LegalDocumentRepository;
import com.jobhub.repository.support.SupportContactRepository;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.provider.ProviderMarketLookupService;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LegalAndHelpServiceTest {
    LegalDocumentRepository documents = mock(LegalDocumentRepository.class);
    MarketRepository markets = mock(MarketRepository.class);
    LegalDocumentService legal = new LegalDocumentService(documents, markets);

    private static LegalDocument doc(long id, String type, String language, Long marketId, String audience, LocalDate effective) {
        LegalDocument d = new LegalDocument(); d.setDocumentId(id); d.setType(type); d.setLanguage(language);
        d.setMarketId(marketId); d.setAudience(audience); d.setEffectiveDate(effective); d.setVersion("v" + id);
        d.setTitle("T" + id); d.setStatus("PUBLISHED"); d.setPublishedAt(LocalDateTime.now());
        return d;
    }

    @Test
    void currentPrefersLanguageThenMarketThenAudienceThenNewest() {
        Market lk = new Market(); lk.setMarketId(1L); lk.setTimezone("Asia/Colombo");
        when(markets.findById(1L)).thenReturn(Optional.of(lk));
        LocalDate d1 = LocalDate.of(2026, 1, 1), d2 = LocalDate.of(2026, 6, 1);
        when(documents.findEffective(any(), any(), any(), eq(1L))).thenReturn(List.of(
                doc(1, "PRIVACY_POLICY", "en", 1L, "SERVICE_PROVIDER", d2),
                doc(2, "PRIVACY_POLICY", "si", null, "ALL", d1),
                doc(3, "TERMS_OF_SERVICE", "en", null, "ALL", d1),
                doc(4, "TERMS_OF_SERVICE", "en", 1L, "ALL", d1),
                doc(5, "TERMS_OF_SERVICE", "en", 1L, "ALL", d2)));
        var result = legal.current(null, "SERVICE_PROVIDER", 1L, "si-LK");
        assertThat(result.documents()).extracting("documentId").containsExactly(2L, 5L);
        verify(documents).findEffective(any(), eq(List.of("SERVICE_PROVIDER", "ALL")), eq(List.of("si", "en")), eq(1L));
    }

    @Test
    void invalidInputsAreCoded() {
        assertThatThrownBy(() -> legal.current("COOKIES", null, null, null)).extracting("code").isEqualTo("INVALID_TYPE");
        assertThatThrownBy(() -> legal.current(null, "ADMIN", null, null)).extracting("code").isEqualTo("INVALID_AUDIENCE");
        assertThatThrownBy(() -> legal.current(null, null, null, "english!")).extracting("code").isEqualTo("INVALID_LANGUAGE");
        when(markets.findById(9L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> legal.current(null, null, 9L, null)).extracting("code").isEqualTo("MARKET_NOT_FOUND");
    }

    @Test
    void publishedVersionsAreImmutable() {
        LegalDocument published = doc(7, "PRIVACY_POLICY", "en", null, "ALL", LocalDate.now());
        when(documents.findById(7L)).thenReturn(Optional.of(published));
        LegalWrite in = new LegalWrite("PRIVACY_POLICY", "ALL", null, "en", "v7", "T", "https://x.example", null, LocalDate.now());
        assertThatThrownBy(() -> legal.update(7L, in)).isInstanceOf(ConflictException.class)
                .extracting("code").isEqualTo("LEGAL_DOCUMENT_NOT_EDITABLE");
        assertThatThrownBy(() -> legal.publish(7L)).extracting("code").isEqualTo("LEGAL_DOCUMENT_NOT_DRAFT");
        LegalWrite empty = new LegalWrite("PRIVACY_POLICY", "ALL", null, "en", "v8", "T", " ", null, LocalDate.now());
        assertThatThrownBy(() -> legal.create(empty)).extracting("code").isEqualTo("LEGAL_CONTENT_REQUIRED");
    }

    @Test
    void helpFallsBackToEnglishAndUsesProviderMarket() {
        HelpFaqRepository faqs = mock(HelpFaqRepository.class);
        SupportContactRepository contacts = mock(SupportContactRepository.class);
        ProviderMarketLookupService providerMarkets = mock(ProviderMarketLookupService.class);
        HelpCenterService help = new HelpCenterService(faqs, contacts, markets, providerMarkets);
        Market lk = new Market(); lk.setMarketId(1L); lk.setLocale("si_LK");
        when(markets.findById(1L)).thenReturn(Optional.of(lk));
        when(providerMarkets.findActiveMarketId(8L)).thenReturn(1L);
        HelpFaq faq = new HelpFaq(); faq.setFaqId(3L); faq.setQuestion("Q"); faq.setAnswer("A");
        when(faqs.findVisible(eq("si"), any(), eq(1L))).thenReturn(List.of());
        when(faqs.findVisible(eq("en"), any(), eq(1L))).thenReturn(List.of(faq));

        var result = help.help(new AuthenticatedUser(8L, "p", null, "ACTIVE", List.of("SERVICE_PROVIDER")), null, null, null);
        assertThat(result.marketId()).isEqualTo(1L);
        assertThat(result.requestedLanguage()).isEqualTo("si");
        assertThat(result.language()).isEqualTo("en");
        assertThat(result.faqs()).hasSize(1);
        assertThat(result.supportCategories()).extracting("code").contains("BOOKING", "PAYOUT", "OTHER");
        assertThatThrownBy(() -> help.help(new AuthenticatedUser(8L, "p", null, "ACTIVE", List.of("SERVICE_PROVIDER")), null, null, "CUSTOMER"))
                .extracting("code").isEqualTo("AUDIENCE_NOT_ALLOWED");
    }
}

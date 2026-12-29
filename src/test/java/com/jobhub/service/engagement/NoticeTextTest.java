package com.jobhub.service.engagement;

import com.jobhub.entity.finance.PaymentInstrument;
import com.jobhub.entity.provider.ServiceOption;
import com.jobhub.entity.provider.ServiceProviderDocument;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class NoticeTextTest {
    private final EntityManager em = mock(EntityManager.class);
    private final NoticeText texts = new NoticeText(em);

    @Test
    void documentNameAndStatus() {
        var d = new ServiceProviderDocument();
        d.setDocumentName("NIC Front");
        when(em.find(ServiceProviderDocument.class, 7L)).thenReturn(d);
        var t = texts.general("DOCUMENT_REVIEW_UPDATED", "DOCUMENT", 7L, "k", Map.of("status", "APPROVED"));
        assertThat(t).containsExactly("NIC Front approved", "Your NIC Front document was approved.");
        t = texts.general("DOCUMENT_REVIEW_UPDATED", "DOCUMENT", 7L, "k", Map.of("status", "REJECTED"));
        assertThat(t[0]).isEqualTo("NIC Front rejected");
    }

    @Test
    void serviceNameFromOptionIds() {
        var o = new ServiceOption();
        o.setName("Hospital Caregiver");
        when(em.find(ServiceOption.class, 1L)).thenReturn(o);
        var t = texts.general("SERVICE_REVIEW_UPDATED", "ASSIGNMENT", 3L, "k", Map.of("optionIds", "[1]", "status", "APPROVED"));
        assertThat(t[0]).isEqualTo("Hospital Caregiver approved");
    }

    @Test
    void bankNeverShowsDigits() {
        var m = new PaymentInstrument();
        m.setDisplayLabel("Commercial Bank •••• 1234");
        when(em.find(PaymentInstrument.class, 9L)).thenReturn(m);
        var t = texts.general("BANK_ACCOUNT_REVIEW_UPDATED", "PAYMENT_METHOD", 9L, "k", Map.of("status", "VERIFIED"));
        assertThat(String.join(" ", t)).contains("Commercial Bank").doesNotContain("1234");
    }

    @Test
    void missingItemFallsBackToCatalog() {
        var t = texts.general("DOCUMENT_REVIEW_UPDATED", "DOCUMENT", 99L, "k", Map.of("status", "APPROVED"));
        assertThat(t).containsExactly(GeneralNoticeCatalog.text("DOCUMENT_REVIEW_UPDATED"));
    }

    @Test
    void securityFromOperationKey() {
        assertThat(texts.general("SECURITY_UPDATED", "USER", 1L, "phone-change:5", Map.of())[0]).isEqualTo("Phone number changed");
    }
}

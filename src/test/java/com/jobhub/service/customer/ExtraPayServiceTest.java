package com.jobhub.service.customer;

import com.jobhub.dto.job.BookingRequestsApi.ExtraPayChoice;
import com.jobhub.dto.job.BookingRequestsApi.ExtraPaySettingsUpdate;
import com.jobhub.entity.job.BookingRequestPolicy;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.job.BookingRequestPolicyRepository;
import com.jobhub.service.audit.AuditService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ExtraPayServiceTest {
    private static final BigDecimal BASE = new BigDecimal("1800.00");
    private final BookingRequestPolicyRepository policies = mock(BookingRequestPolicyRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final ExtraPayService service = new ExtraPayService(policies, audit);
    private final BookingRequestPolicy policy = new BookingRequestPolicy();

    {
        policy.setOptionId(1L);
        when(policies.findById(1L)).thenReturn(Optional.of(policy));
    }

    @Test
    void defaultsSuggestFiveTenAndTwentyPercentUpToHalfThePrice() {
        var options = ExtraPayService.options(9L, policy, "LKR", BASE, null);
        assertThat(options.available()).isTrue();
        assertThat(options.choices()).extracting(ExtraPayChoice::extraAmount).containsExactly(
                new BigDecimal("90.00"), new BigDecimal("180.00"), new BigDecimal("360.00"));
        assertThat(options.choices().get(1).totalAmount()).isEqualByComparingTo("1980");
        assertThat(options.customAllowed()).isTrue();
        assertThat(options.minimumExtraAmount()).isEqualByComparingTo("0");
        assertThat(options.maximumExtraAmount()).isEqualByComparingTo("900");
    }

    @Test
    void laterRetriesOnlyOfferMoreThanAlreadyAdded() {
        var options = ExtraPayService.options(9L, policy, "LKR", BASE, new BigDecimal("180.00"));
        assertThat(options.choices()).extracting(ExtraPayChoice::percentage).containsExactly(new BigDecimal("20.00"));
        assertThat(options.minimumExtraAmount()).isEqualByComparingTo("180");
    }

    @Test
    void extraForValidatesAgainstPreviousMaximumAndCustomSetting() {
        assertThat(ExtraPayService.extraFor(policy, BASE, null, null)).isNull();
        assertThat(ExtraPayService.extraFor(policy, BASE, null, new BigDecimal("250"))).isEqualByComparingTo("250");
        assertThat(ExtraPayService.extraFor(policy, BASE, new BigDecimal("180.00"), null)).isEqualByComparingTo("180");
        assertThatThrownBy(() -> ExtraPayService.extraFor(policy, BASE, new BigDecimal("180.00"), new BigDecimal("90")))
                .hasMessageContaining("cannot be lower");
        assertThatThrownBy(() -> ExtraPayService.extraFor(policy, BASE, null, new BigDecimal("900.01")))
                .hasMessageContaining("at most LKR 900.00");
        policy.setExtraPayCustomAllowed(false);
        assertThat(ExtraPayService.extraFor(policy, BASE, null, new BigDecimal("360"))).isEqualByComparingTo("360");
        assertThatThrownBy(() -> ExtraPayService.extraFor(policy, BASE, null, new BigDecimal("250")))
                .hasMessageContaining("suggested");
        policy.setExtraPayEnabled(false);
        assertThatThrownBy(() -> ExtraPayService.extraFor(policy, BASE, null, new BigDecimal("90")))
                .hasMessageContaining("not available");
        assertThat(ExtraPayService.options(9L, policy, "LKR", BASE, null).available()).isFalse();
    }

    @Test
    void adminUpdatesSortsAndRejectsSuggestionsAboveTheMaximum() {
        var saved = service.update(7L, 1L, new ExtraPaySettingsUpdate(true,
                List.of(new BigDecimal("15"), new BigDecimal("5"), new BigDecimal("25")), false, new BigDecimal("40")));
        assertThat(saved.percentages()).containsExactly(new BigDecimal("5.00"), new BigDecimal("15.00"), new BigDecimal("25.00"));
        assertThat(saved.customAllowed()).isFalse();
        assertThat(policy.getExtraPayPercentages()).isEqualTo("5.00,15.00,25.00");
        verify(audit).record(eq(7L), eq("EXTRA_PAY_SETTINGS_UPDATED"), eq("SERVICE_OPTION"), eq(1L), any(), any());

        assertThatThrownBy(() -> service.update(7L, 1L, new ExtraPaySettingsUpdate(true,
                List.of(new BigDecimal("60")), true, new BigDecimal("50")))).hasMessageContaining("above maxPercentage");
        assertThatThrownBy(() -> service.update(7L, 1L, new ExtraPaySettingsUpdate(true,
                List.of(new BigDecimal("5"), new BigDecimal("5.00")), true, new BigDecimal("50")))).hasMessageContaining("different");
        assertThatThrownBy(() -> service.settings(2L)).isInstanceOf(ResourceNotFoundException.class);
    }
}

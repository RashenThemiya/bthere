package com.jobhub.service.customer;

import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.repository.job.ProviderPenaltyRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.service.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PenaltyHoldTest {
    private final ServiceProviderRepository providers = mock(ServiceProviderRepository.class);
    private final ProviderPenaltyRepository penalties = mock(ProviderPenaltyRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final PenaltyHold hold = new PenaltyHold(providers, penalties, audit);
    private final ServiceProvider provider = new ServiceProvider();

    @BeforeEach
    void setUp() {
        provider.setServiceProviderId(15L); provider.setUserId(9L); provider.setStatus("ACTIVE");
        when(providers.findByUserId(9L)).thenReturn(Optional.of(provider));
    }

    private void owes(String amount) {
        when(penalties.outstandingTotal(9L, "LKR")).thenReturn(new BigDecimal(amount));
    }

    @Test
    void owingMoreThanTheLimitHoldsAndOnlyPayingInFullReleases() {
        owes("1000.00");
        assertThat(hold.update(9L)).isEqualTo("ACTIVE");

        owes("1000.01");
        assertThat(hold.update(9L)).isEqualTo(PenaltyHold.STATUS);
        verify(audit).record(isNull(), eq("PROVIDER_PENALTY_HOLD"), eq("SERVICE_PROVIDER"), eq(15L), any(), any());

        owes("200.00"); // paid most of it, still on hold
        assertThat(hold.update(9L)).isEqualTo(PenaltyHold.STATUS);

        owes("0.00");
        assertThat(hold.update(9L)).isEqualTo("ACTIVE");
        verify(audit).record(isNull(), eq("PROVIDER_PENALTY_HOLD_RELEASED"), eq("SERVICE_PROVIDER"), eq(15L), any(), any());
        verify(providers, times(2)).save(provider);
    }

    @Test
    void suspensionIsNeverChangedHere() {
        provider.setStatus("SUSPENDED");
        owes("5000.00");
        assertThat(hold.update(9L)).isEqualTo("SUSPENDED");
        owes("0.00");
        assertThat(hold.update(9L)).isEqualTo("SUSPENDED");
        verify(providers, never()).save(any());
    }

    @Test
    void nonProvidersAndUnknownStatusesAreLeftAlone() {
        assertThat(hold.update(null)).isNull();
        when(providers.findByUserId(10L)).thenReturn(Optional.empty());
        assertThat(hold.update(10L)).isNull();
        provider.setStatus(null);
        owes("5000.00");
        assertThat(hold.update(9L)).isNull();
        verify(providers, never()).save(any());
    }

    @Test
    void statusHelpers() {
        assertThat(PenaltyHold.blocksNewBookings("SUSPENDED")).isTrue();
        assertThat(PenaltyHold.blocksNewBookings(PenaltyHold.STATUS)).isTrue();
        assertThat(PenaltyHold.blocksNewBookings("ACTIVE")).isFalse();
        assertThat(PenaltyHold.blocksNewBookings(null)).isFalse();
        assertThat(PenaltyHold.worksExistingBookings(PenaltyHold.STATUS)).isTrue();
        assertThat(PenaltyHold.worksExistingBookings("SUSPENDED")).isFalse();
    }
}

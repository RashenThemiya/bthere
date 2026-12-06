package com.jobhub.service.customer;

import com.jobhub.dto.job.CancellationApi.Cancel;
import com.jobhub.dto.job.CancellationApi.Quote;
import com.jobhub.entity.job.BookingRequest;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.job.JobCancellation;
import com.jobhub.entity.market.Market;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.repository.job.BookingRequestRepository;
import com.jobhub.repository.job.JobCancellationRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.market.RefundPolicyRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.service.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BookingExtensionServiceTest {
    private final BookingRequestRepository requests = mock(BookingRequestRepository.class);
    private final JobRepository jobs = mock(JobRepository.class);
    private final JobCancellationRepository cancellations = mock(JobCancellationRepository.class);
    private final ServiceProviderRepository providers = mock(ServiceProviderRepository.class);
    private final MarketRepository markets = mock(MarketRepository.class);
    private final RefundPolicyRepository policies = mock(RefundPolicyRepository.class);
    private final BookingRequestService bookingRequests = mock(BookingRequestService.class);
    private final BookingCancellationService bookingCancellations = mock(BookingCancellationService.class);
    private final AuditService audit = mock(AuditService.class);
    private final BookingExtensionService service = new BookingExtensionService(requests, jobs, cancellations, providers,
            markets, policies, bookingRequests, bookingCancellations, audit);

    private final BookingRequest parent = new BookingRequest(), ext = new BookingRequest();
    private final Job parentJob = new Job(), extJob = new Job();

    @BeforeEach
    void setUp() {
        var market = new Market(); market.setMarketId(1L); market.setTimezone("UTC");
        when(markets.findById(1L)).thenReturn(Optional.of(market));
        var provider = new ServiceProvider(); provider.setServiceProviderId(15L); provider.setUserId(9L);
        when(providers.findById(15L)).thenReturn(Optional.of(provider));
        parent.setRequestId(1L); parent.setJobId(70L); parent.setUserId(5L); parent.setStatus("IN_PROGRESS");
        parentJob.setJobId(70L); parentJob.setJobStatus("IN_PROGRESS"); parentJob.setAssignedServiceProviderId(15L);
        parentJob.setActualStartDatetime(LocalDateTime.now(ZoneOffset.UTC).minusHours(3));
        ext.setRequestId(2L); ext.setJobId(71L); ext.setUserId(5L); ext.setExtendsJobId(70L); ext.setStatus("CONFIRMED");
        extJob.setJobId(71L); extJob.setMarketId(1L); extJob.setJobStatus("CONFIRMED"); extJob.setAssignedServiceProviderId(15L);
        extJob.setPaymentMethod("CARD"); extJob.setPaymentStatus("PAID"); extJob.setCurrencyCode("LKR");
        extJob.setExpectedAmount(new BigDecimal("1650.00")); extJob.setPlatformFee(new BigDecimal("165.00"));
        extJob.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC).minusSeconds(30));
        when(requests.lockById(2L)).thenReturn(Optional.of(ext));
        when(requests.findByJobId(70L)).thenReturn(Optional.of(parent));
        when(jobs.findById(70L)).thenReturn(Optional.of(parentJob));
        when(jobs.lockPaymentJob(71L)).thenReturn(Optional.of(extJob));
        when(cancellations.findByJobId(71L)).thenReturn(Optional.empty());
        var row = new JobCancellation(); row.setCancellationId(4L);
        when(bookingCancellations.settle(any(), any(), any(), any(), any())).thenReturn(row);
    }

    @Test
    void sameProviderExtensionStartsByItselfAtItsStartTime() {
        assertThat(service.advance(2L)).isEqualTo("STARTED");
        verify(bookingRequests).startExtension(ext, extJob);
        verifyNoInteractions(bookingCancellations);
    }

    @Test
    void nothingHappensBeforeTheStartOrForAnotherProvider() {
        extJob.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(5));
        assertThat(service.advance(2L)).isNull();
        extJob.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        extJob.setAssignedServiceProviderId(16L);
        assertThat(service.advance(2L)).isNull();
        verify(bookingRequests, never()).startExtension(any(), any());
    }

    @Test
    void cancelledEarlierPartRefundsThePaidExtensionInFullWithoutPenalty() {
        parentJob.setJobStatus("CANCELLED"); parent.setStatus("CANCELLED");
        extJob.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC).plusHours(2));
        assertThat(service.advance(2L)).isEqualTo("CANCELLED");
        var quote = ArgumentCaptor.forClass(Quote.class);
        var cancel = ArgumentCaptor.forClass(Cancel.class);
        verify(bookingRequests).autoCancelConfirmed(ext, 9L);
        verify(bookingCancellations).settle(eq(ext), eq(extJob), quote.capture(), isNull(), cancel.capture());
        assertThat(quote.getValue().refundAmount()).isEqualByComparingTo("1650");
        assertThat(quote.getValue().penaltyAmount()).isEqualByComparingTo("0");
        assertThat(cancel.getValue().reason()).isEqualTo(BookingExtensionService.PARENT_CANCELLED);
        assertThat(ext.getOutcomeReason()).isEqualTo(BookingExtensionService.PARENT_CANCELLED);
        verify(bookingCancellations, never()).chargePenalty(any(), any(), any(), any(), any());
    }

    @Test
    void earlierPartNeverStartedOrUnderNoShowReviewCancelsTheExtension() {
        parentJob.setActualStartDatetime(null); parent.setStatus("CONFIRMED"); parentJob.setJobStatus("CONFIRMED");
        assertThat(service.advance(2L)).isEqualTo("CANCELLED");
        verify(bookingCancellations).settle(eq(ext), eq(extJob), any(), isNull(),
                argThat(c -> BookingExtensionService.PARENT_NOT_STARTED.equals(c.reason())));

        ext.setStatus("CONFIRMED"); parent.setStatus("NO_SHOW_REVIEW");
        assertThat(service.advance(2L)).isEqualTo("CANCELLED");
    }

    @Test
    void unpaidExtensionRequestsStopWhenTheEarlierPartIsCancelled() {
        ext.setStatus("MATCHING");
        assertThat(service.advance(2L)).isNull();
        parent.setStatus("CANCELLED");
        assertThat(service.advance(2L)).isEqualTo("STOPPED");
        verify(bookingRequests).cancelUnpaidExtension(ext);
        verifyNoInteractions(bookingCancellations);
    }
}

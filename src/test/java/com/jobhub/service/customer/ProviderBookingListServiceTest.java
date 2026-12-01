package com.jobhub.service.customer;

import com.jobhub.dto.job.ProviderBookingListApi;
import com.jobhub.entity.job.BookingDispatchEvent;
import com.jobhub.entity.job.BookingRequest;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.market.Market;
import com.jobhub.entity.provider.ServiceOption;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.entity.provider.ServiceProviderType;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.job.BookingDispatchEventRepository;
import com.jobhub.repository.job.BookingRequestRepository;
import com.jobhub.repository.job.JobCustomFieldAnswerRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.entity.job.JobCustomFieldAnswer;
import com.jobhub.exception.InvalidInputException;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.provider.ServiceOptionRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.repository.provider.ServiceProviderTypeRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProviderBookingListServiceTest {
    @Mock JobRepository jobs;
    @Mock BookingRequestRepository requests;
    @Mock BookingDispatchEventRepository events;
    @Mock ServiceProviderRepository providers;
    @Mock ServiceOptionRepository options;
    @Mock ServiceProviderTypeRepository serviceTypes;
    @Mock MarketRepository markets;
    @Mock JobCustomFieldAnswerRepository answers;
    @InjectMocks ProviderBookingListService service;

    @Test
    void mapsCardsWithRequestIdNamesRoleUtcTimesAndCursors() {
        provider();
        BookingDispatchEvent last = new BookingDispatchEvent(); last.setEventId(812L);
        when(events.findTopByUserIdOrderByEventIdDesc(9L)).thenReturn(Optional.of(last));
        Job unpaid = job(503L, 5L, "AWAITING_PAYMENT");
        Job team = job(502L, 77L, "IN_PROGRESS");
        Job third = job(501L, 5L, "CONFIRMED");
        when(jobs.findProviderBookings(eq(5L), eq(ProviderBookingListService.ACTIVE), eq(RatingService.INACTIVE_ASSIGNMENTS),
                eq(Long.MAX_VALUE), eq(PageRequest.of(0, 3)))).thenReturn(List.of(unpaid, team, third));
        BookingRequest request = new BookingRequest();
        request.setRequestId(4401L); request.setJobId(503L); request.setStatus("AWAITING_CUSTOMER_CONFIRMATION");
        request.setConfirmationExpiresAt(Instant.parse("2026-12-01T05:00:00Z"));
        when(requests.findAllByJobIdIn(List.of(503L, 502L))).thenReturn(List.of(request));
        ServiceOption option = new ServiceOption(); option.setOptionId(12L); option.setName("Home care");
        when(options.findAllById(List.of(12L))).thenReturn(List.of(option));
        ServiceProviderType type = new ServiceProviderType(); type.setServiceProviderTypeId(3L); type.setName("Caregiver");
        when(serviceTypes.findAllById(List.of(3L))).thenReturn(List.of(type));
        Market market = new Market(); market.setMarketId(1L); market.setTimezone("Asia/Colombo");
        when(markets.findById(1L)).thenReturn(Optional.of(market));

        var page = service.list(9L, null, null, 2, null);

        assertThat(page.scope()).isEqualTo("ACTIVE");
        assertThat(page.eventCursor()).isEqualTo(812L);
        assertThat(page.nextCursor()).isEqualTo("502");
        assertThat(page.items()).hasSize(2);
        var card = page.items().get(0);
        assertThat(card.jobId()).isEqualTo(503L);
        assertThat(card.requestId()).isEqualTo(4401L);
        assertThat(card.requestStatus()).isEqualTo("AWAITING_CUSTOMER_CONFIRMATION");
        assertThat(card.paymentDeadlineAt()).isEqualTo(Instant.parse("2026-12-01T05:00:00Z"));
        assertThat(card.role()).isEqualTo("PRIMARY");
        assertThat(card.serviceName()).isEqualTo("Caregiver");
        assertThat(card.optionName()).isEqualTo("Home care");
        assertThat(card.marketTimezone()).isEqualTo("Asia/Colombo");
        assertThat(card.startDatetimeUtc()).isEqualTo(Instant.parse("2026-12-02T03:30:00Z"));
        assertThat(card.providerEarnings()).isEqualByComparingTo("4500.00");
        assertThat(page.items().get(1).role()).isEqualTo("TEAM_MEMBER");
        assertThat(page.items().get(1).requestId()).isNull();
        assertThat(page.items().get(1).paymentDeadlineAt()).isNull();
    }

    @Test
    void followsCursorAndFiltersStatusWithinScope() {
        provider();
        when(events.findTopByUserIdOrderByEventIdDesc(9L)).thenReturn(Optional.empty());
        when(jobs.findProviderBookings(eq(5L), eq(Set.of("COMPLETED")), any(), eq(480L), any())).thenReturn(List.of());

        var page = service.list(9L, "history", List.of("completed"), 20, "480");

        assertThat(page.scope()).isEqualTo("HISTORY");
        assertThat(page.items()).isEmpty();
        assertThat(page.nextCursor()).isNull();
        assertThat(page.eventCursor()).isZero();
    }

    @Test
    void rejectsBadInputAndUnknownProvider() {
        provider();
        assertThatThrownBy(() -> service.list(9L, "OPEN", null, null, null)).hasMessage("scope must be ACTIVE, HISTORY or ALL");
        assertThatThrownBy(() -> service.list(9L, "ACTIVE", List.of("COMPLETED"), null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageStartingWith("status COMPLETED is not in scope ACTIVE");
        assertThatThrownBy(() -> service.list(9L, null, null, 101, null)).hasMessage("limit must be between 1 and 100");
        assertThatThrownBy(() -> service.list(9L, null, null, null, "abc")).hasMessage("Invalid cursor");
        when(providers.findByUserId(10L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.list(10L, null, null, null, null)).isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(jobs);
    }

    @Test
    void cardsCarryHospitalNameFromOneBatchedAnswerQuery() {
        provider();
        when(events.findTopByUserIdOrderByEventIdDesc(9L)).thenReturn(Optional.empty());
        Job a = job(503L, 5L, "CONFIRMED");
        Job b = job(502L, 5L, "CONFIRMED");
        Job c = job(501L, 5L, "CONFIRMED");
        when(jobs.findProviderBookings(eq(5L), eq(ProviderBookingListService.ACTIVE), any(), eq(Long.MAX_VALUE), any()))
                .thenReturn(List.of(a, b, c));
        when(answers.findAllByJobIdInAndFieldCode(List.of(503L, 502L, 501L), "CG_HOSPITAL_NAME"))
                .thenReturn(List.of(answer(503L, "\" Colombo General Hospital \""), answer(502L, "\"  \""), answer(501L, "42")));

        var page = service.list(9L, null, null, 10, null);

        assertThat(page.scheduledDate()).isNull();
        assertThat(page.items()).extracting(ProviderBookingListApi.Card::hospitalName)
                .containsExactly("Colombo General Hospital", null, null);
        verify(answers).findAllByJobIdInAndFieldCode(any(), any());
    }

    @Test
    void scheduledDateFiltersInQueryAndBindsCursorToFilters() {
        provider();
        when(events.findTopByUserIdOrderByEventIdDesc(9L)).thenReturn(Optional.empty());
        var from = LocalDateTime.of(2026, 12, 2, 0, 0);
        var to = LocalDateTime.of(2026, 12, 3, 0, 0);
        when(jobs.findProviderBookingsStartingBetween(eq(5L), eq(ProviderBookingListService.ALL), any(), eq(Long.MAX_VALUE),
                eq(from), eq(to), eq(PageRequest.of(0, 2)))).thenReturn(List.of(job(503L, 5L, "CONFIRMED"), job(502L, 5L, "COMPLETED")));

        var first = service.list(9L, "ALL", null, 1, null, "2026-12-02");

        assertThat(first.scheduledDate()).isEqualTo(java.time.LocalDate.of(2026, 12, 2));
        assertThat(first.items()).extracting(ProviderBookingListApi.Card::jobId).containsExactly(503L);
        String next = first.nextCursor();
        assertThat(next).startsWith("d1.");

        when(jobs.findProviderBookingsStartingBetween(eq(5L), eq(ProviderBookingListService.ALL), any(), eq(503L),
                eq(from), eq(to), any())).thenReturn(List.of());
        assertThat(service.list(9L, "all", null, 1, next, "2026-12-02").items()).isEmpty();

        assertThatThrownBy(() -> service.list(9L, "ALL", null, 1, next, "2026-12-03"))
                .isInstanceOf(InvalidInputException.class).hasMessageContaining("different scheduledDate, scope or status");
        assertThatThrownBy(() -> service.list(9L, "HISTORY", null, 1, next, "2026-12-02"))
                .isInstanceOf(InvalidInputException.class).hasMessageContaining("different scheduledDate, scope or status");
        assertThatThrownBy(() -> service.list(9L, "ALL", null, 1, next, null))
                .isInstanceOf(InvalidInputException.class).hasMessageContaining("scheduledDate-filtered list");
        assertThatThrownBy(() -> service.list(9L, "ALL", null, 1, "503", "2026-12-02"))
                .isInstanceOf(InvalidInputException.class).hasMessageContaining("without scheduledDate");
        assertThatThrownBy(() -> service.list(9L, "ALL", null, 1, "d1.%%%", "2026-12-02")).hasMessage("Invalid cursor");
        verify(jobs, never()).findProviderBookings(any(), any(), any(), any(), any());
    }

    @Test
    void rejectsInvalidScheduledDate() {
        provider();
        for (String bad : List.of("2026-02-30", "2026-2-3", "02/12/2026", "2026-12-01T00:00")) {
            assertThatThrownBy(() -> service.list(9L, "ALL", null, null, null, bad))
                    .isInstanceOf(InvalidInputException.class)
                    .hasMessage("scheduledDate must be a valid date in YYYY-MM-DD format");
        }
        verifyNoInteractions(jobs);
    }

    private static JobCustomFieldAnswer answer(Long jobId, String json) {
        JobCustomFieldAnswer a = new JobCustomFieldAnswer();
        a.setJobId(jobId); a.setFieldCode("CG_HOSPITAL_NAME"); a.setValueJson(json);
        return a;
    }

    private void provider() {
        ServiceProvider provider = new ServiceProvider(); provider.setServiceProviderId(5L);
        when(providers.findByUserId(9L)).thenReturn(Optional.of(provider));
    }

    private static Job job(Long id, Long assigned, String status) {
        Job job = new Job();
        job.setJobId(id); job.setAssignedServiceProviderId(assigned); job.setJobStatus(status);
        job.setServiceProviderTypeId(3L); job.setServiceOptionId(12L); job.setMarketId(1L);
        job.setStartDatetime(LocalDateTime.of(2026, 12, 2, 9, 0));
        job.setExpectedEndDatetime(LocalDateTime.of(2026, 12, 2, 13, 0));
        job.setCurrencyCode("LKR"); job.setExpectedAmount(new BigDecimal("5000.00"));
        job.setPlatformFee(new BigDecimal("500.00")); job.setProviderEarnings(new BigDecimal("4500.00"));
        job.setDeliveryMode("PROVIDER_TO_CUSTOMER");
        return job;
    }
}

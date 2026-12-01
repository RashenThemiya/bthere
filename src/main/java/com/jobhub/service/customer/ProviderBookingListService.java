package com.jobhub.service.customer;

import com.jobhub.dto.job.ProviderBookingListApi.Card;
import com.jobhub.dto.job.ProviderBookingListApi.Page;
import com.jobhub.entity.job.BookingDispatchEvent;
import com.jobhub.entity.job.BookingRequest;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.market.Market;
import com.jobhub.entity.provider.ServiceOption;
import com.jobhub.entity.provider.ServiceProviderType;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.job.BookingDispatchEventRepository;
import com.jobhub.repository.job.BookingRequestRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.provider.ServiceOptionRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.repository.provider.ServiceProviderTypeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Read-only provider booking list used to recover bookings on a fresh device. Never creates, accepts, pays
 * or otherwise changes a booking.
 */
@Service
@RequiredArgsConstructor
public class ProviderBookingListService {
    static final Set<String> ACTIVE = new LinkedHashSet<>(List.of("AWAITING_PAYMENT", "CONFIRMED", "IN_PROGRESS",
            "AWAITING_COMPLETION_CONFIRMATION", "NO_SHOW_REVIEW"));
    static final Set<String> HISTORY = new LinkedHashSet<>(List.of("COMPLETED", "CANCELLED"));
    /** ALL also includes PENDING legacy direct bookings that never went through booking-requests. */
    static final Set<String> ALL;
    static {
        Set<String> all = new LinkedHashSet<>(ACTIVE);
        all.addAll(HISTORY);
        all.add("PENDING");
        ALL = Collections.unmodifiableSet(all);
    }
    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 100;

    private final JobRepository jobs;
    private final BookingRequestRepository requests;
    private final BookingDispatchEventRepository events;
    private final ServiceProviderRepository providers;
    private final ServiceOptionRepository options;
    private final ServiceProviderTypeRepository serviceTypes;
    private final MarketRepository markets;

    @Transactional(readOnly = true)
    public Page list(Long userId, String scope, List<String> statuses, Integer limit, String cursor) {
        Long providerId = providerId(userId);
        String normalizedScope = scope == null || scope.isBlank() ? "ACTIVE" : scope.trim().toUpperCase(Locale.ROOT);
        Set<String> allowed = switch (normalizedScope) {
            case "ACTIVE" -> ACTIVE;
            case "HISTORY" -> HISTORY;
            case "ALL" -> ALL;
            default -> throw new IllegalArgumentException("scope must be ACTIVE, HISTORY or ALL");
        };
        Set<String> selected = selectedStatuses(statuses, allowed, normalizedScope);
        int size = limit == null ? DEFAULT_LIMIT : limit;
        if (size < 1 || size > MAX_LIMIT) throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT);
        long before = parseCursor(cursor);

        // Read the event cursor first: anything that changes after this point arrives as a later event.
        long eventCursor = events.findTopByUserIdOrderByEventIdDesc(userId).map(BookingDispatchEvent::getEventId).orElse(0L);
        List<Job> page = jobs.findProviderBookings(providerId, selected, RatingService.INACTIVE_ASSIGNMENTS,
                before, PageRequest.of(0, size + 1));
        boolean more = page.size() > size;
        if (more) page = page.subList(0, size);
        String next = more ? String.valueOf(page.get(page.size() - 1).getJobId()) : null;
        return new Page(normalizedScope, cards(providerId, page), next, eventCursor, Instant.now());
    }

    private List<Card> cards(Long providerId, List<Job> page) {
        if (page.isEmpty()) return List.of();
        List<Long> jobIds = page.stream().map(Job::getJobId).toList();
        Map<Long, BookingRequest> byJob = requests.findAllByJobIdIn(jobIds).stream()
                .collect(Collectors.toMap(BookingRequest::getJobId, r -> r, (a, b) -> a));
        Map<Long, ServiceOption> optionById = new HashMap<>();
        options.findAllById(page.stream().map(Job::getServiceOptionId).filter(Objects::nonNull).distinct().toList())
                .forEach(o -> optionById.put(o.getOptionId(), o));
        Map<Long, ServiceProviderType> typeById = new HashMap<>();
        serviceTypes.findAllById(page.stream().map(Job::getServiceProviderTypeId).filter(Objects::nonNull).distinct().toList())
                .forEach(t -> typeById.put(t.getServiceProviderTypeId(), t));
        Function<Long, Optional<Market>> marketLookup = MarketTime.cached(markets::findById);
        return page.stream().map(job -> card(providerId, job, byJob.get(job.getJobId()),
                optionById.get(job.getServiceOptionId()), typeById.get(job.getServiceProviderTypeId()), marketLookup)).toList();
    }

    private Card card(Long providerId, Job job, BookingRequest request, ServiceOption option,
                      ServiceProviderType type, Function<Long, Optional<Market>> marketLookup) {
        MarketTime market = MarketTime.of(job, marketLookup);
        ServiceTimes times = serviceTimes(job, marketLookup);
        Instant paymentDeadline = request != null && "AWAITING_PAYMENT".equals(job.getJobStatus())
                ? request.getConfirmationExpiresAt() : null;
        return new Card(job.getJobId(), request == null ? null : request.getRequestId(), job.getJobStatus(),
                request == null ? null : request.getStatus(), job.getPaymentMethod(), job.getPaymentStatus(),
                paymentDeadline, providerId.equals(job.getAssignedServiceProviderId()) ? "PRIMARY" : "TEAM_MEMBER",
                job.getServiceProviderTypeId(), type == null ? null : type.getName(),
                job.getServiceOptionId(), option == null ? null : option.getName(),
                job.getDeliveryMode(), job.getSchedulingModel(),
                job.getFulfillmentModel() == null ? "ONE_TO_ONE" : job.getFulfillmentModel(),
                job.getProviderLocationId(), job.getMeetingPointName(), job.getLatitude(), job.getLongitude(),
                job.getDestinationAddress(), job.getDestinationLatitude(), job.getDestinationLongitude(),
                job.getCurrencyCode(), job.getExpectedAmount(), job.getPlatformFee(), job.getProviderEarnings(),
                market.marketId(), market.marketTimezone(), job.getStartDatetime(), job.getExpectedEndDatetime(),
                market.startUtc(), market.endUtc(),
                times.actualStartedAt(), times.actualFinishedAt(), times.completionConfirmedAt());
    }

    /** A missing/invalid market must not fail the whole list; the card just has no UTC service times. */
    private static ServiceTimes serviceTimes(Job job, Function<Long, Optional<Market>> marketLookup) {
        try {
            return ServiceTimes.of(job, marketLookup);
        } catch (RuntimeException e) {
            return new ServiceTimes(null, null, job.getCompletionConfirmedAt());
        }
    }

    private static Set<String> selectedStatuses(List<String> statuses, Set<String> allowed, String scope) {
        if (statuses == null || statuses.isEmpty()) return allowed;
        Set<String> selected = new LinkedHashSet<>();
        for (String raw : statuses) {
            for (String part : raw.split(",")) {
                if (part.isBlank()) continue;
                String status = part.trim().toUpperCase(Locale.ROOT);
                if (!allowed.contains(status)) {
                    throw new IllegalArgumentException("status " + status + " is not in scope " + scope
                            + "; allowed: " + String.join(", ", allowed));
                }
                selected.add(status);
            }
        }
        return selected.isEmpty() ? allowed : selected;
    }

    private static long parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) return Long.MAX_VALUE;
        try {
            long value = Long.parseLong(cursor.trim());
            if (value < 1) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid cursor");
        }
    }

    private Long providerId(Long userId) {
        return providers.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Service provider profile has not been completed"))
                .getServiceProviderId();
    }
}

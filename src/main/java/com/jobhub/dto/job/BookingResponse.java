package com.jobhub.dto.job;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.List;

public record BookingResponse(
        Long jobId,
        Long serviceTypeId,
        Long optionId,
        Long providerId,
        List<Long> providerIds,
        String deliveryMode,
        String schedulingModel,
        String fulfillmentModel,
        Integer capacityUsed,
        Long providerLocationId,
        String meetingPointName,
        BigDecimal latitude,
        BigDecimal longitude,
        LocalDateTime startDatetime,
        LocalDateTime expectedEndDatetime,
        BigDecimal destinationLatitude,
        BigDecimal destinationLongitude,
        String destinationAddress,
        BigDecimal estimatedDistanceKm,
        Integer estimatedDurationMinutes,
        Long rateId,
        String currencyCode,
        BigDecimal expectedAmount,
        String paymentMethod,
        String paymentStatus,
        String status,
        Map<String, JsonNode> answers,
        JsonNode pricingSelections,
        JsonNode pricingSnapshot,
        BigDecimal platformFeePercentage,
        BigDecimal platformFee,
        BigDecimal providerEarnings,
        /** UTC; null until the provider verifies the START code. */
        java.time.Instant actualStartedAt,
        /** UTC; null until the provider finishes the service. */
        java.time.Instant actualFinishedAt,
        /** UTC; null until the customer confirms completion. */
        java.time.Instant completionConfirmedAt,
        /** Market the booking belongs to; startDatetime and expectedEndDatetime are local times in its zone. */
        Long marketId,
        /** IANA zone of the market, e.g. Asia/Colombo. */
        String marketTimezone,
        /** startDatetime as a UTC instant. */
        java.time.Instant startDatetimeUtc,
        /** expectedEndDatetime as a UTC instant. */
        java.time.Instant expectedEndDatetimeUtc,
        /** UTC time this CONFIRMED, unstarted booking will be cancelled automatically; null otherwise. */
        java.time.Instant autoCancelAt,
        /** Null, PROVIDER_ARRIVED or START_CODE_TRIED: auto-cancel waits for the end of the service window. */
        String autoCancelHold,
        /** Who cancelled, why and the refund; null unless the booking is CANCELLED. */
        CancellationApi.CancellationSummary cancellation,
        /** Booking request that created this job; null for legacy direct bookings. */
        Long requestId,
        /** Main service (service type) name. */
        String serviceName,
        /** Service option display name; never replaced by the service name. */
        String optionName
) {}

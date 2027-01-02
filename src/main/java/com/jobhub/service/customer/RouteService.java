package com.jobhub.service.customer;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobhub.dto.job.LiveTrackingApi.*;
import com.jobhub.exception.ApiException;
import com.jobhub.exception.TooManyRequestsException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.sql.Timestamp;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * In-app directions through Google Routes API (Compute Routes, Essentials: DRIVE + TRAFFIC_UNAWARE, only the
 * polyline/distance/duration fields). The API key never leaves the server.
 *
 * Google Maps Platform terms: route content is not cached or stored here, so each answer is a fresh call passed
 * straight through; the apps must draw it on a Google Map with Google attribution. To stay within the free tier,
 * calls are limited per booking side by a cooldown and a per-booking cap, and in total by a monthly cap.
 */
@Slf4j
@Service
public class RouteService {
    static final String FIELD_MASK = "routes.distanceMeters,routes.duration,routes.polyline.encodedPolyline";
    static final String PROVIDER = "PROVIDER", CUSTOMER = "CUSTOMER";
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy-MM");

    private final LiveTrackingService tracking;
    private final JdbcTemplate jdbc;
    private final RestClient client;
    private final String apiKey, endpoint;
    private final int monthlyCap, cooldownSeconds, maxPerBooking;
    private final Clock clock;

    @Autowired
    public RouteService(LiveTrackingService tracking, JdbcTemplate jdbc, RestClient.Builder builder,
                        @Value("${app.routes.google-api-key:}") String apiKey,
                        @Value("${app.routes.endpoint:https://routes.googleapis.com/directions/v2:computeRoutes}") String endpoint,
                        @Value("${app.routes.monthly-cap:9000}") int monthlyCap,
                        @Value("${app.routes.cooldown-seconds:30}") int cooldownSeconds,
                        @Value("${app.routes.max-per-booking:40}") int maxPerBooking) {
        this(tracking, jdbc, builder.requestFactory(timeouts()).build(), apiKey, endpoint, monthlyCap, cooldownSeconds,
                maxPerBooking, Clock.systemUTC());
    }

    RouteService(LiveTrackingService tracking, JdbcTemplate jdbc, RestClient client, String apiKey, String endpoint,
                 int monthlyCap, int cooldownSeconds, int maxPerBooking, Clock clock) {
        this.tracking = tracking; this.jdbc = jdbc; this.client = client;
        this.apiKey = apiKey == null ? "" : apiKey.trim(); this.endpoint = endpoint;
        this.monthlyCap = monthlyCap; this.cooldownSeconds = cooldownSeconds; this.maxPerBooking = maxPerBooking;
        this.clock = clock;
    }

    private static JdkClientHttpRequestFactory timeouts() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        return factory;
    }

    public Route providerRoute(Long userId, Long jobId, String deviceId, RouteRequest input) {
        var leg = input.isPreview()
                ? tracking.providerPreviewLeg(userId, jobId, input.latitude(), input.longitude(), input.target())
                : tracking.providerRouteLeg(userId, jobId, deviceId, input.latitude(), input.longitude(), input.target());
        // Previews share the provider side's cooldown, per-booking cap and monthly cap.
        return route(leg, PROVIDER);
    }

    public Route customerRoute(Long userId, Long jobId, Long providerId) {
        return route(tracking.customerRouteLeg(userId, jobId, providerId), CUSTOMER);
    }

    private Route route(RouteLeg leg, String requester) {
        if (apiKey.isEmpty()) throw unavailable();
        reserveBookingSlot(leg, requester);
        reserveMonthlySlot();
        JsonNode body = call(leg);
        JsonNode route = body == null ? null : body.path("routes").path(0);
        String polyline = route == null ? "" : route.path("polyline").path("encodedPolyline").asText("");
        if (route == null || route.isMissingNode() || polyline.isEmpty())
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "NO_ROUTE", "No driving route was found to this location");
        return new Route(polyline, route.path("distanceMeters").asLong(0), seconds(route.path("duration").asText("0s")),
                new RoutePoint(leg.originLatitude(), leg.originLongitude()), leg.target(), clock.instant());
    }

    private JsonNode call(RouteLeg leg) {
        Map<String, Object> request = Map.of(
                "origin", waypoint(leg.originLatitude(), leg.originLongitude()),
                "destination", waypoint(leg.target().latitude(), leg.target().longitude()),
                "travelMode", "DRIVE",
                "routingPreference", "TRAFFIC_UNAWARE");
        try {
            return client.post().uri(endpoint)
                    .header("X-Goog-Api-Key", apiKey)
                    .header("X-Goog-FieldMask", FIELD_MASK)
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                    .body(request).retrieve().body(JsonNode.class);
        } catch (RuntimeException e) {
            log.warn("Routes API call failed for job {}: {}", leg.jobId(), e.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private static Map<String, Object> waypoint(java.math.BigDecimal lat, java.math.BigDecimal lng) {
        return Map.of("location", Map.of("latLng", Map.of("latitude", lat, "longitude", lng)));
    }

    /** Google returns durations like "240s" or "12.5s". */
    static long seconds(String duration) {
        try { return Math.round(Double.parseDouble(duration.replace("s", ""))); } catch (NumberFormatException e) { return 0; }
    }

    private void reserveBookingSlot(RouteLeg leg, String requester) {
        Instant now = clock.instant();
        jdbc.update("INSERT IGNORE INTO route_request_usage (job_id, service_provider_id, requester, last_requested_at, calls) "
                + "VALUES (?, ?, ?, ?, 0)", leg.jobId(), leg.providerId(), requester, Timestamp.from(Instant.EPOCH));
        int updated = jdbc.update("UPDATE route_request_usage SET last_requested_at = ?, calls = calls + 1 "
                        + "WHERE job_id = ? AND service_provider_id = ? AND requester = ? AND last_requested_at <= ? AND calls < ?",
                Timestamp.from(now), leg.jobId(), leg.providerId(), requester,
                Timestamp.from(now.minusSeconds(cooldownSeconds)), maxPerBooking);
        if (updated == 1) return;
        var row = jdbc.queryForMap("SELECT last_requested_at, calls FROM route_request_usage "
                + "WHERE job_id = ? AND service_provider_id = ? AND requester = ?", leg.jobId(), leg.providerId(), requester);
        if (((Number) row.get("calls")).intValue() >= maxPerBooking)
            throw new TooManyRequestsException("The route limit for this booking has been reached", 0, "ROUTE_LIMIT_REACHED");
        Instant last = ((Timestamp) row.get("last_requested_at")).toInstant();
        long wait = Math.max(1, cooldownSeconds - Duration.between(last, now).toSeconds());
        throw new TooManyRequestsException("Routes can be requested once every " + cooldownSeconds + " seconds", wait,
                "ROUTE_COOLDOWN");
    }

    private void reserveMonthlySlot() {
        String month = MONTH.format(clock.instant().atZone(ZoneOffset.UTC));
        jdbc.update("INSERT IGNORE INTO route_monthly_usage (usage_month, calls) VALUES (?, 0)", month);
        if (jdbc.update("UPDATE route_monthly_usage SET calls = calls + 1 WHERE usage_month = ? AND calls < ?", month, monthlyCap) == 0) {
            log.warn("Routes API monthly cap of {} reached for {}", monthlyCap, month);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "ROUTE_QUOTA_EXHAUSTED", "Directions are unavailable right now");
        }
    }

    private static ApiException unavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "ROUTE_UNAVAILABLE", "Directions are unavailable right now");
    }
}

package com.jobhub.service.customer;

import com.jobhub.dto.job.LiveTrackingApi.*;
import com.jobhub.exception.ApiException;
import com.jobhub.exception.TooManyRequestsException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.*;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class RouteServiceTest {
    static final String URL = "https://routes.test/computeRoutes";
    final Instant now = Instant.parse("2026-12-30T10:00:00Z");
    LiveTrackingService tracking = mock(LiveTrackingService.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    MockRestServiceServer google;
    RouteService service;
    final RouteLeg leg = new RouteLeg(29L, 7L, new BigDecimal("6.9147"), new BigDecimal("79.853"),
            new Target("PICKUP", new BigDecimal("6.92"), new BigDecimal("79.86"), "Main St"));

    @BeforeEach void setup() {
        RestClient.Builder builder = RestClient.builder();
        google = MockRestServiceServer.bindTo(builder).build();
        service = new RouteService(tracking, jdbc, builder.build(), "key", URL, 9000, 30, 40, Clock.fixed(now, ZoneOffset.UTC));
        lenient().when(tracking.providerRouteLeg(eq(1L), eq(29L), any(), any(), any(), any())).thenReturn(leg);
        lenient().when(tracking.providerPreviewLeg(eq(1L), eq(29L), any(), any(), any())).thenReturn(leg);
        when(jdbc.update(startsWith("UPDATE"), any(Object[].class))).thenReturn(1);
    }

    Route ask() { return service.providerRoute(1L, 29L, "phone-a", new RouteRequest(leg.originLatitude(), leg.originLongitude())); }

    @Test void passesGoogleResultThroughUsingEssentialsOnly() {
        google.expect(requestTo(URL))
                .andExpect(header("X-Goog-Api-Key", "key"))
                .andExpect(header("X-Goog-FieldMask", RouteService.FIELD_MASK))
                .andExpect(jsonPath("$.travelMode").value("DRIVE"))
                .andExpect(jsonPath("$.routingPreference").value("TRAFFIC_UNAWARE"))
                .andExpect(jsonPath("$.destination.location.latLng.latitude").value(6.92))
                .andRespond(withSuccess("{\"routes\":[{\"distanceMeters\":1600,\"duration\":\"240s\","
                        + "\"polyline\":{\"encodedPolyline\":\"abc\"}}]}", MediaType.APPLICATION_JSON));
        Route route = ask();
        assertThat(route.encodedPolyline()).isEqualTo("abc");
        assertThat(route.distanceMeters()).isEqualTo(1600);
        assertThat(route.durationSeconds()).isEqualTo(240);
        assertThat(route.target().label()).isEqualTo("PICKUP");
        google.verify();
    }

    @Test void previewUsesReadOnlyLegAndSkipsLiveTracking() {
        google.expect(requestTo(URL)).andRespond(withSuccess("{\"routes\":[{\"distanceMeters\":900,\"duration\":\"120s\","
                + "\"polyline\":{\"encodedPolyline\":\"p\"}}]}", MediaType.APPLICATION_JSON));
        Route route = service.providerRoute(1L, 29L, "phone-b",
                new RouteRequest(leg.originLatitude(), leg.originLongitude(), true, "DESTINATION"));
        assertThat(route.encodedPolyline()).isEqualTo("p");
        verify(tracking).providerPreviewLeg(1L, 29L, leg.originLatitude(), leg.originLongitude(), "DESTINATION");
        verify(tracking, never()).providerRouteLeg(any(), any(), any(), any(), any(), any());
        verify(tracking, never()).providerRouteLeg(any(), any(), any(), any(), any());
    }

    @Test void emptyResultIsNoRoute() {
        google.expect(requestTo(URL)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::ask).isInstanceOf(ApiException.class).hasFieldOrPropertyWithValue("code", "NO_ROUTE");
    }

    @Test void googleFailureIsUnavailable() {
        google.expect(requestTo(URL)).andRespond(withServerError());
        assertThatThrownBy(this::ask).isInstanceOf(ApiException.class).hasFieldOrPropertyWithValue("code", "ROUTE_UNAVAILABLE");
    }

    @Test void cooldownTellsWhenToRetryWithoutCallingGoogle() {
        when(jdbc.update(startsWith("UPDATE route_request_usage"), any(Object[].class))).thenReturn(0);
        when(jdbc.queryForMap(anyString(), any(Object[].class)))
                .thenReturn(Map.of("calls", 3, "last_requested_at", Timestamp.from(now.minusSeconds(10))));
        assertThatThrownBy(this::ask).isInstanceOf(TooManyRequestsException.class)
                .hasFieldOrPropertyWithValue("code", "ROUTE_COOLDOWN").hasFieldOrPropertyWithValue("retryAfterSeconds", 20L);
        google.verify();
    }

    @Test void monthlyCapStopsCalls() {
        when(jdbc.update(startsWith("UPDATE route_monthly_usage"), any(Object[].class))).thenReturn(0);
        assertThatThrownBy(this::ask).isInstanceOf(ApiException.class).hasFieldOrPropertyWithValue("code", "ROUTE_QUOTA_EXHAUSTED");
        google.verify();
    }

    @Test void missingKeyIsUnavailable() {
        var off = new RouteService(tracking, jdbc, RestClient.create(), "", URL, 9000, 30, 40, Clock.systemUTC());
        assertThatThrownBy(() -> off.customerRoute(1L, 29L, null)).isInstanceOf(ApiException.class)
                .hasFieldOrPropertyWithValue("code", "ROUTE_UNAVAILABLE");
    }

    @Test void parsesDurations() {
        assertThat(RouteService.seconds("12.6s")).isEqualTo(13);
        assertThat(RouteService.seconds("bad")).isZero();
    }
}

package com.jobhub.service.engagement;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class RedisNotificationFanoutTest {
    private record LegacyEnvelope(Long userId, String audience, String message) {}

    @Test
    void previousSpringMapperCanReadNewEnvelopeDuringRollingDeployment() throws Exception {
        var springMapper = Jackson2ObjectMapperBuilder.json().build();
        var newEnvelope = "{\"userId\":7,\"audience\":\"CUSTOMER\",\"message\":\"{}\",\"origin\":\"new-node\"}";

        assertThat(springMapper.readValue(newEnvelope, LegacyEnvelope.class).userId()).isEqualTo(7L);
    }

    @Test
    void localDeliveryDoesNotDependOnSubscriptionAndOwnEchoIsNotDuplicated() {
        var redis = mock(StringRedisTemplate.class);
        var sockets = mock(NotificationSockets.class);
        var mapper = new ObjectMapper();
        var fanout = new RedisNotificationFanout(redis, mock(RedisConnectionFactory.class), sockets, mapper, "test-channel");
        try {
            var published = org.mockito.ArgumentCaptor.forClass(String.class);
            fanout.send(7L, "CUSTOMER", Map.of("type", "NEW"));
            verify(sockets).sendJson(eq(7L), eq("CUSTOMER"), anyString());
            verify(redis).convertAndSend(eq("test-channel"), published.capture());

            var ownEcho = mock(Message.class);
            when(ownEcho.getBody()).thenReturn(published.getValue().getBytes(StandardCharsets.UTF_8));
            fanout.onMessage(ownEcho, null);
            verify(sockets, times(1)).sendJson(eq(7L), eq("CUSTOMER"), anyString());

            // A message from an older server has no origin field and must still arrive.
            var legacy = mock(Message.class);
            when(legacy.getBody()).thenReturn("{\"userId\":7,\"audience\":\"CUSTOMER\",\"message\":\"{}\"}"
                    .getBytes(StandardCharsets.UTF_8));
            fanout.onMessage(legacy, null);
            verify(sockets, times(2)).sendJson(eq(7L), eq("CUSTOMER"), anyString());
        } finally {
            fanout.shutdown();
        }
    }

    @Test
    void failedRedisPublishStillDeliversLocallyOnce() {
        var redis = mock(StringRedisTemplate.class);
        var sockets = mock(NotificationSockets.class);
        when(redis.convertAndSend(eq("test-channel"), anyString())).thenThrow(new IllegalStateException("offline"));
        var fanout = new RedisNotificationFanout(redis, mock(RedisConnectionFactory.class), sockets, new ObjectMapper(), "test-channel");
        try {
            fanout.send(7L, "CUSTOMER", Map.of("type", "NEW"));
            verify(sockets, times(1)).sendJson(eq(7L), eq("CUSTOMER"), anyString());
        } finally {
            fanout.shutdown();
        }
    }
}

package com.jobhub.service.engagement;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NotificationSocketsConcurrencyTest {
    @Test
    void simultaneousConnectionsStayRegisteredAndRespectThePerInstanceLimit() throws Exception {
        var sockets = new NotificationSockets(new ObjectMapper());
        var pool = Executors.newFixedThreadPool(32);
        var ready = new CountDownLatch(32);
        var start = new CountDownLatch(1);
        var futures = new ArrayList<java.util.concurrent.Future<?>>();
        try {
            for (int i = 0; i < 32; i++) {
                WebSocketSession raw = mock(WebSocketSession.class);
                Map<String, Object> attributes = new ConcurrentHashMap<>();
                when(raw.getId()).thenReturn("session-" + i);
                when(raw.getAttributes()).thenReturn(attributes);
                when(raw.isOpen()).thenReturn(true);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    sockets.add(1L, "CUSTOMER", raw);
                    return null;
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (var future : futures) future.get(10, TimeUnit.SECONDS);
            assertThat(sockets.count(1L, "CUSTOMER")).isEqualTo(NotificationSockets.MAX_SOCKETS_PER_INBOX);
        } finally {
            start.countDown();
            pool.shutdownNow();
        }
    }
}

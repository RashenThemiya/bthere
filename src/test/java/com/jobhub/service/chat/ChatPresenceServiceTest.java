package com.jobhub.service.chat;

import com.jobhub.entity.chat.ChatPresence;
import com.jobhub.exception.ApiException;
import com.jobhub.repository.chat.ChatPresenceRepository;
import com.jobhub.security.AuthenticatedUser;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ChatPresenceServiceTest {
    ChatPresenceRepository repo = mock(ChatPresenceRepository.class);
    ChatPresenceService service = new ChatPresenceService(repo);

    private static ChatPresence row(long user, String app, String state, Instant seen) {
        var p = new ChatPresence();
        p.setUserId(user); p.setApp(app); p.setState(state); p.setLastSeenAt(seen);
        return p;
    }

    @Test
    void freshForegroundIsOnlineStaleIsOfflineBackgroundIsOffline() {
        Instant now = Instant.now();
        when(repo.findAllByUserIdIn(any())).thenReturn(List.of(
                row(1, "CUSTOMER", "FOREGROUND", now.minusSeconds(10)),
                row(2, "PROVIDER", "FOREGROUND", now.minusSeconds(200)),
                row(3, "PROVIDER", "OFFLINE", now.minusSeconds(5))));
        var map = service.lookup(List.of(1L, 2L, 3L, 4L));
        assertThat(map.get("1:CUSTOMER").state()).isEqualTo("ONLINE");
        assertThat(map.get("2:PROVIDER").state()).isEqualTo("OFFLINE");
        assertThat(map.get("2:PROVIDER").updatedAt()).isEqualTo(now.minusSeconds(200).plus(ChatPresenceService.TTL));
        assertThat(map.get("3:PROVIDER").state()).isEqualTo("OFFLINE");
        assertThat(map).doesNotContainKey("4:CUSTOMER");
    }

    @Test
    void reportRejectsAppNotOwnedByAccount() {
        var customer = new AuthenticatedUser(1L, "c", null, "ACTIVE", List.of("CUSTOMER"));
        assertThatThrownBy(() -> service.report(customer, "PROVIDER", "FOREGROUND")).isInstanceOf(ApiException.class);
    }

    @Test
    void foregroundReportReturnsExpiry() {
        when(repo.findById(any())).thenReturn(Optional.empty());
        var customer = new AuthenticatedUser(1L, "c", null, "ACTIVE", List.of("CUSTOMER"));
        var r = service.report(customer, null, "FOREGROUND");
        assertThat(r.app()).isEqualTo("CUSTOMER");
        assertThat(r.presence()).isEqualTo("ONLINE");
        assertThat(r.expiresAt()).isNotNull();
        assertThat(service.report(customer, null, "BACKGROUND").expiresAt()).isNull();
    }
}

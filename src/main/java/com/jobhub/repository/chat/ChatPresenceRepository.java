package com.jobhub.repository.chat;

import com.jobhub.entity.chat.ChatPresence;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface ChatPresenceRepository extends JpaRepository<ChatPresence, ChatPresence.Key> {
    List<ChatPresence> findAllByUserIdIn(Collection<Long> userIds);

    @Modifying
    @Query("update ChatPresence p set p.state = 'OFFLINE', p.lastSeenAt = :now where p.userId = :userId")
    int markOffline(Long userId, Instant now);
}

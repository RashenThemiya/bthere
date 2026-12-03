package com.jobhub.repository.support;

import com.jobhub.entity.support.SupportTicket;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface SupportTicketRepository extends JpaRepository<SupportTicket, Long> {
    Optional<SupportTicket> findByTicketIdAndUserId(Long ticketId, Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from SupportTicket t where t.ticketId = :id")
    Optional<SupportTicket> lockById(@Param("id") Long id);

    Optional<SupportTicket> findByUserIdAndIdempotencyKey(Long userId, String idempotencyKey);

    /** Marks replies read without touching the optimistic-lock version, so it never conflicts with a reply. */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update SupportTicket t set t.unreadReplies = 0 where t.ticketId = :id and t.unreadReplies <> 0")
    int markRead(@Param("id") Long id);

    long countByUserIdAndCreatedAtAfter(Long userId, LocalDateTime after);

    /** The user's tickets, newest first, keyset-paged by ticketId (beforeId = Long.MAX_VALUE for the first page). */
    @Query("""
            select t from SupportTicket t
            where t.userId = :userId and t.status in :statuses and t.ticketId < :beforeId
            order by t.ticketId desc
            """)
    List<SupportTicket> findPage(@Param("userId") Long userId, @Param("statuses") Collection<String> statuses,
                                 @Param("beforeId") Long beforeId, Pageable page);

    @Query("""
            select t from SupportTicket t
            where t.status in :statuses and (:audience is null or t.audience = :audience)
              and (:marketId is null or t.marketId = :marketId) and (:userId is null or t.userId = :userId)
            order by t.lastMessageAt desc, t.ticketId desc
            """)
    Page<SupportTicket> adminSearch(@Param("statuses") Collection<String> statuses, @Param("audience") String audience,
                                    @Param("marketId") Long marketId, @Param("userId") Long userId, Pageable page);
}

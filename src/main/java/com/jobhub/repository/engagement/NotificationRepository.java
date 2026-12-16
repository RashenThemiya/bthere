package com.jobhub.repository.engagement;

import com.jobhub.entity.engagement.Notification;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.LocalDateTime;
import java.util.Optional;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    @Query("select n from Notification n where n.userId=:userId and n.audience=:audience"
            + " and (:unreadOnly=false or n.isRead=false) order by n.notificationId desc")
    Page<Notification> inbox(@Param("userId") Long userId, @Param("audience") String audience,
                             @Param("unreadOnly") boolean unreadOnly, Pageable pageable);
    @Query("select n from Notification n where n.userId=:user and n.audience=:audience and (:unread=false or n.isRead=false) and n.notificationType in :types order by n.notificationId desc")
    Page<Notification> filteredInbox(@Param("user") Long user,@Param("audience") String audience,@Param("unread") boolean unread,@Param("types") java.util.Collection<String> types,Pageable page);

    @Query("select count(n) from Notification n where n.userId=:userId and n.audience=:audience and n.isRead=false")
    long countUnread(@Param("userId") Long userId, @Param("audience") String audience);

    Optional<Notification> findByNotificationIdAndUserIdAndAudience(Long notificationId, Long userId, String audience);

    @Modifying
    @Query("update Notification n set n.isRead=true, n.readAt=:now"
            + " where n.userId=:userId and n.audience=:audience and n.isRead=false")
    int markAllRead(@Param("userId") Long userId, @Param("audience") String audience, @Param("now") LocalDateTime now);

    boolean existsByEventId(Long eventId);
    Optional<Notification> findByNoticeKey(String noticeKey);
    Optional<Notification> findByEventId(Long eventId);
}

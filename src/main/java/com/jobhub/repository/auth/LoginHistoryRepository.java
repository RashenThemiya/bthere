package com.jobhub.repository.auth;

import com.jobhub.entity.auth.LoginHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;

public interface LoginHistoryRepository extends JpaRepository<LoginHistory, Long> {
    /** Failed re-authentications (wrong current password) in a window, for throttling. */
    long countByUserIdAndProviderAndStatusAndCreatedAtAfter(Long userId, String provider, String status, LocalDateTime after);
}

package com.jobhub.service.engagement;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.time.LocalDateTime;

/** Retires inbox presentation only. Booking events, audit evidence and financial records are unaffected. */
@Component @RequiredArgsConstructor
public class NotificationRetention {
    private final JdbcTemplate jdbc;
    @Value("${notifications.retention-days:90}") private int days;
    @Scheduled(fixedDelayString="${notifications.retention-scan-ms:3600000}",initialDelayString="${notifications.retention-initial-ms:120000}")
    public void cleanup() {
        if(days<=0)return;
        jdbc.update("DELETE FROM notification WHERE created_at<? LIMIT 1000",LocalDateTime.now().minusDays(Math.max(30,days)));
        jdbc.update("DELETE FROM notification_deduplication WHERE created_at<? LIMIT 1000",LocalDateTime.now().minusDays(Math.max(180,days+90)));
    }
}

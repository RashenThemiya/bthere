package com.jobhub.service.provider;

import com.jobhub.service.engagement.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.Import;
import static org.assertj.core.api.Assertions.*;

/** Exercises the existing registration regressions with the real durable notification hook enabled. */
@Import({BusinessNotices.class,GeneralNoticeWriter.class})
class RegistrationNotificationIntegrationTest extends RegistrationSubmissionIntegrationTest {
    @Override @BeforeEach void setup() throws Exception {
        super.setup();
        jdbc.execute("CREATE TABLE IF NOT EXISTS notification_push_delivery(notification_id BIGINT PRIMARY KEY,state VARCHAR(20),attempts INT,next_attempt_at DATETIME(6),expires_at DATETIME(6),delivered_device_ids VARCHAR(512),FOREIGN KEY(notification_id) REFERENCES notification(notification_id) ON DELETE CASCADE)");
        jdbc.update("DELETE FROM notification_push_delivery");jdbc.update("DELETE FROM notification");
    }
    @Test void committedSubmissionAndNetworkRetryProduceOneInboxNotice() {
        var session=begin(option);var input=submitBody(session,option);
        service.submit(provider.getUserId(),session.submissionId(),input);
        service.submit(provider.getUserId(),session.submissionId(),input);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE user_id=? AND notification_type='SERVICE_APPLICATION_SUBMITTED'",Long.class,provider.getUserId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification_push_delivery",Long.class)).isEqualTo(1);
    }
    @Test void invalidApplicationDoesNotNotifyOrCreateDeliveryWork() {
        field(option,"TEXT");var session=begin(option);
        assertThatThrownBy(()->service.submit(provider.getUserId(),session.submissionId(),submitBody(session,option))).isInstanceOf(RuntimeException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification",Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification_push_delivery",Long.class)).isZero();
    }
}

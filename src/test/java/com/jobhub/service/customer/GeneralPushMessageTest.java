package com.jobhub.service.customer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.entity.engagement.Notification;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.assertj.core.api.Assertions.*;

class GeneralPushMessageTest {
    @Test void lockScreenTextDoesNotEchoInboxContentsAndUsesSeparateChannel() {
        var n=new Notification();n.setNotificationId(42L);n.setNotificationType("DOCUMENT_REVIEW_UPDATED");
        n.setTitle("PRIVATE IDENTITY");n.setMessage("PRIVATE DOCUMENT NOTES");n.setReferenceType("DOCUMENT");n.setReferenceId(8L);
        n.setContextJson("{\"revisionId\":\"test-revision\"}");
        var payload=new BookingPushGateway(new ObjectMapper(),"","").generalMessage("test-device",n,Instant.parse("2026-12-16T00:00:00Z"));
        assertThat(payload.toString()).doesNotContain("PRIVATE");
        assertThat(payload.at("/android/notification/channel_id").asText()).isEqualTo("general_updates");
        assertThat(payload.at("/data/notificationId").asText()).isEqualTo("42");
        assertThat(payload.at("/data/referenceId").asText()).isEqualTo("8");
        assertThat(payload.at("/apns/headers/apns-push-type").asText()).isEqualTo("alert");
    }
}

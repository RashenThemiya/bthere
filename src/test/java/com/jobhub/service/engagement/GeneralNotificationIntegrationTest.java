package com.jobhub.service.engagement;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.entity.auth.User;
import com.jobhub.entity.auth.UserDevice;
import com.jobhub.repository.auth.*;
import com.jobhub.repository.engagement.NotificationRepository;
import com.jobhub.service.customer.BookingPushGateway;
import com.jobhub.controller.customer.BookingDeviceController.Registration;
import com.jobhub.security.AuthenticatedUser;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.*;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest(properties={"spring.flyway.enabled=false","spring.jpa.hibernate.ddl-auto=create-drop","spring.datasource.url=jdbc:h2:mem:general-notices;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1","spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.username=sa","spring.datasource.password=","logging.level.org.hibernate.SQL=OFF"},showSql=false)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@Import({GeneralNotificationIntegrationTest.Config.class,GeneralNoticeWriter.class,NotificationService.class,GeneralNotificationDelivery.class,DeviceRegistrationService.class,DeviceSessionLifecycle.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class GeneralNotificationIntegrationTest {
    @org.springframework.test.context.DynamicPropertySource
    static void disposableMysql(org.springframework.test.context.DynamicPropertyRegistry properties) {
        String url=System.getenv("EVIDENCE_TEST_MYSQL_URL");if(url==null)return;
        if(!url.matches("jdbc:mysql://127\\.0\\.0\\.1:33119/carehub_test(?:\\?.*)?"))throw new IllegalArgumentException("Only the isolated local notification MySQL database is allowed");
        properties.add("spring.datasource.url",()->url);properties.add("spring.datasource.driver-class-name",()->"com.mysql.cj.jdbc.Driver");properties.add("spring.datasource.username",()->"root");properties.add("spring.datasource.password",()->"");
    }
    @TestConfiguration static class Config {@Bean ObjectMapper mapper(){return new ObjectMapper().findAndRegisterModules();}}
    @Autowired GeneralNoticeWriter writer;
    @Autowired NotificationService notices;
    @Autowired GeneralNotificationDelivery delivery;
    @Autowired DeviceRegistrationService registration;
    @Autowired JdbcTemplate jdbc;
    @Autowired NotificationRepository inbox;
    @Autowired UserDeviceRepository devices;
    @Autowired UserRepository users;
    @Autowired PlatformTransactionManager transactions;
    @Autowired UserSessionRepository sessions;
    @Autowired DeviceSessionLifecycle lifecycle;
    @MockitoBean BookingPushGateway gateway;
    User owner,other;
    @BeforeEach void setup() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS notification_push_delivery(notification_id BIGINT PRIMARY KEY,state VARCHAR(20),attempts INT,next_attempt_at DATETIME(6),expires_at DATETIME(6),delivered_device_ids VARCHAR(512),FOREIGN KEY(notification_id) REFERENCES notification(notification_id) ON DELETE CASCADE)");
        jdbc.update("DELETE FROM notification_push_delivery");inbox.deleteAll();devices.deleteAll();
        owner=user();other=user();when(gateway.enabled()).thenReturn(true);
    }
    User user(){var u=new User();u.setUsername("qa-"+UUID.randomUUID());u.setStatus("ACTIVE");return users.saveAndFlush(u);}
    AuthenticatedUser actor(User u){return new AuthenticatedUser(u.getUserId(),u.getUsername(),null,"ACTIVE",List.of("SERVICE_PROVIDER"));}
    void notice(String key){writer.write(owner.getUserId(),"PROVIDER","SERVICE_APPLICATION_SUBMITTED","Submitted","Open the app","SERVICE_ASSIGNMENT",123L,key,Map.of("assignmentId","123"));}
    void due(){jdbc.update("UPDATE notification_push_delivery SET next_attempt_at=?",java.time.LocalDateTime.now().minusMinutes(1));}
    @Test void retriesCreateOneInboxAndOneDurableWorkItem() {
        notice("submission-123");notice("submission-123");
        assertThat(inbox.count()).isEqualTo(1);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification_push_delivery",Long.class)).isEqualTo(1);
        var view=notices.list(owner.getUserId(),"PROVIDER",false,0,20).getContent().get(0);
        assertThat(view.referenceId()).isEqualTo(123L);assertThat(view.data()).containsEntry("assignmentId","123");
        assertThat(notices.list(other.getUserId(),"PROVIDER",false,0,20)).isEmpty();
    }
    @Test void businessRollbackLeavesNeitherInboxNorPushWork() {
        var tx=new TransactionTemplate(transactions);tx.execute(s -> {notice("rollback");s.setRollbackOnly();return null;});
        assertThat(inbox.count()).isZero();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification_push_delivery",Long.class)).isZero();
    }
    @Test void dismissedNotificationCannotReappearWhenItsSourceRetries() {
        notice("dismissed-event");long id=inbox.findAll().get(0).getNotificationId();
        notices.delete(owner.getUserId(),"PROVIDER",id);notice("dismissed-event");assertThat(inbox.count()).isZero();
    }
    @Test void pushFailureCannotUndoCommittedInboxAndRetriesOnlyFailedDevices() throws Exception {
        var good=registration.register(actor(owner),new Registration("good","ANDROID",null,"install-good","PROVIDER",null));
        registration.register(actor(owner),new Registration("retry","ANDROID",null,"install-retry","PROVIDER",null));
        when(gateway.sendGeneral(eq("good"),any())).thenReturn(true);
        when(gateway.sendGeneral(eq("retry"),any())).thenThrow(new IllegalStateException("transport down"));
        notice("delivery");delivery.scan();assertThat(inbox.count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT state FROM notification_push_delivery",String.class)).isEqualTo("PENDING");
        due();when(gateway.sendGeneral(eq("retry"),any())).thenReturn(true);delivery.scan();
        verify(gateway,times(1)).sendGeneral(eq("good"),any());verify(gateway,times(2)).sendGeneral(eq("retry"),any());
        assertThat(jdbc.queryForObject("SELECT state FROM notification_push_delivery",String.class)).isEqualTo("DELIVERED");
    }
    @Test void invalidTokenIsRetiredWithoutDeletingInbox() throws Exception {
        long id=registration.register(actor(owner),new Registration("invalid","ANDROID",null));
        when(gateway.sendGeneral(anyString(),any())).thenReturn(false);notice("invalid-token");delivery.scan();
        assertThat(devices.findById(id).orElseThrow().getStatus()).isEqualTo("INACTIVE");assertThat(inbox.count()).isEqualTo(1);
    }
    @Test void tokenRotationAndAccountSwitchKeepOneInstallationAndOneActiveOwner() {
        long first=registration.register(actor(owner),new Registration("old","ANDROID",null,"stable-install","PROVIDER",null));
        long rotated=registration.register(actor(owner),new Registration("new","ANDROID",null,"stable-install","PROVIDER",null));
        long switched=registration.register(actor(other),new Registration("new","ANDROID",null,"stable-install","PROVIDER",null));
        assertThat(rotated).isEqualTo(first);assertThat(switched).isEqualTo(first);
        assertThat(devices.findAllByUserIdAndStatusOrderByDeviceIdDesc(owner.getUserId(),"ACTIVE")).isEmpty();
        assertThat(devices.findAllByUserIdAndStatusOrderByDeviceIdDesc(other.getUserId(),"ACTIVE")).hasSize(1);
    }
    @Test void wrongApplicationRoleIsRejectedAndLegacyRegistrationRemainsIdempotent() {
        assertThatThrownBy(()->registration.register(actor(owner),new Registration("x","ANDROID",null,null,"CUSTOMER",null))).hasMessageContaining("does not match");
        assertThat(registration.register(actor(owner),new Registration("legacy","IOS",null))).isEqualTo(registration.register(actor(owner),new Registration("legacy","IOS",null)));
    }
    @Test void ownershipReadDeleteAndCategoryFilteringAreEnforced() {
        notice("ownership");var id=inbox.findAll().get(0).getNotificationId();
        assertThatThrownBy(()->notices.markRead(other.getUserId(),"PROVIDER",id)).hasMessageContaining("not found");
        assertThat(notices.list(owner.getUserId(),"PROVIDER",false,0,20,"SERVICE",null)).hasSize(1);
        assertThat(notices.list(owner.getUserId(),"PROVIDER",false,0,20,"FINANCE",null)).isEmpty();
        var first=notices.markRead(owner.getUserId(),"PROVIDER",id);assertThat(notices.markRead(owner.getUserId(),"PROVIDER",id).readAt()).isEqualTo(first.readAt());
        notices.delete(owner.getUserId(),"PROVIDER",id);assertThat(inbox.count()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification_push_delivery",Long.class)).isZero();
    }
    @Test void sessionBindingAndLateLogoutCannotDeactivateTheNewOwner() {
        var session=new com.jobhub.entity.auth.UserSession();session.setUserId(owner.getUserId());session.setRefreshTokenHash(UUID.randomUUID().toString());session.setExpiresAt(java.time.LocalDateTime.now().plusDays(1));session=sessions.saveAndFlush(session);
        var principal=new AuthenticatedUser(owner.getUserId(),owner.getUsername(),null,"ACTIVE",List.of("SERVICE_PROVIDER"),session.getSessionId());
        long id=registration.register(principal,new Registration("switch-token","ANDROID",null,"switch-installation","PROVIDER",null));
        assertThat(sessions.findById(session.getSessionId()).orElseThrow().getDeviceId()).isEqualTo(id);
        registration.register(actor(other),new Registration("switch-token","ANDROID",null,"switch-installation","PROVIDER",null));
        var old=session;new TransactionTemplate(transactions).execute(s -> {lifecycle.revoke(old);return null;});
        assertThat(devices.findById(id).orElseThrow().getStatus()).isEqualTo("ACTIVE");
        assertThat(devices.findById(id).orElseThrow().getUserId()).isEqualTo(other.getUserId());
    }
    @Test void concurrentAccountsCannotKeepTwoActiveClaimsOnOneToken() throws Exception {
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var calls=List.<java.util.concurrent.Callable<Long>>of(
                ()->registration.register(actor(owner),new Registration("contended","ANDROID",null)),
                ()->registration.register(actor(other),new Registration("contended","ANDROID",null)));
            for(var future:pool.invokeAll(calls))assertThat(future.get(20,java.util.concurrent.TimeUnit.SECONDS)).isPositive();
            assertThat(devices.findAllByDeviceToken("contended").stream().filter(d -> "ACTIVE".equals(d.getStatus())).count()).isEqualTo(1);
        } finally {pool.shutdownNow();}
    }
}

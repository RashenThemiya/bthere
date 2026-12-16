package com.jobhub.service.engagement;

import com.jobhub.repository.engagement.NotificationRepository;
import com.jobhub.repository.auth.UserDeviceRepository;
import com.jobhub.service.customer.BookingPushGateway;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;

/** Separate durable work for non-booking notices; booking dispatch retains its original outbox/acceptance lifecycle. */
@Service @RequiredArgsConstructor
public class GeneralNotificationDelivery {
    private final JdbcTemplate jdbc;
    private final NotificationRepository inbox;
    private final UserDeviceRepository devices;
    private final BookingPushGateway gateway;
    private final PlatformTransactionManager transactions;
    private final com.jobhub.repository.access.UserRoleRepository roles;
    @Scheduled(fixedDelayString="${notifications.push.scan-ms:5000}")
    public void scan() {
        if(!gateway.enabled())return;
        var ids=jdbc.queryForList("SELECT notification_id FROM notification_push_delivery WHERE state='PENDING' AND next_attempt_at<=? ORDER BY notification_id LIMIT 100",Long.class,LocalDateTime.now());
        for(Long id:ids)try {new TransactionTemplate(transactions).execute(s -> {deliver(id);return null;});}
        catch(RuntimeException e) {org.slf4j.LoggerFactory.getLogger(getClass()).warn("General push worker failed: {}",e.getClass().getSimpleName());}
    }
    void deliver(Long id) {
        var rows=jdbc.queryForList("SELECT * FROM notification_push_delivery WHERE notification_id=? FOR UPDATE",id);
        if(rows.isEmpty()||!"PENDING".equals(rows.get(0).get("state")))return;
        var row=rows.get(0);var now=LocalDateTime.now();
        if(time(row.get("next_attempt_at")).isAfter(now))return;
        var n=inbox.findById(id).orElse(null);
        if(n==null||!time(row.get("expires_at")).isAfter(now)) {state(id,"EXPIRED");return;}
        if(n.isRead()) {state(id,"READ");return;}
        // User preferences never suppress the persistent inbox or mandatory security notices.
        var preference=jdbc.queryForList("SELECT transactional_push FROM user_communication_preference WHERE user_id=? ORDER BY preference_id LIMIT 1",n.getUserId());
        if(!"ACCOUNT".equals(GeneralNoticeCatalog.category(n.getNotificationType()))&&!preference.isEmpty()
                && !Boolean.TRUE.equals(preference.get(0).get("transactional_push"))&&!Objects.equals(preference.get(0).get("transactional_push"),1)) {state(id,"DISABLED");return;}
        var delivered=new LinkedHashSet<String>();
        String prior=Objects.toString(row.get("delivered_device_ids"),"");if(!prior.isBlank())delivered.addAll(Arrays.asList(prior.split(",")));
        int accepted=0;boolean failed=false;
        var targets=devices.findAllByUserIdAndStatusOrderByDeviceIdDesc(n.getUserId(),"ACTIVE").stream()
                .filter(d -> d.getAppAudience()!=null?n.getAudience().equals(d.getAppAudience()):legacyAudience(n.getUserId(),n.getAudience())).limit(10).toList();
        for(var device:targets) {
            String deviceId=device.getDeviceId().toString();
            if(delivered.contains(deviceId)){accepted++;continue;}
            try {
                if(gateway.sendGeneral(device.getDeviceToken(),n)) {accepted++;delivered.add(deviceId);}
                else device.setStatus("INACTIVE");
            } catch(Exception e) {if(e instanceof InterruptedException)Thread.currentThread().interrupt();failed=true;}
        }
        int attempts=((Number)row.get("attempts")).intValue()+1;
        String state=accepted>0&&!failed?"DELIVERED":attempts>=8?"FAILED":"PENDING";
        jdbc.update("UPDATE notification_push_delivery SET state=?,attempts=?,next_attempt_at=?,delivered_device_ids=? WHERE notification_id=?",
                state,attempts,now.plusSeconds(Math.min(60,1L<<attempts)),String.join(",",delivered),id);
    }
    private void state(Long id,String state) {jdbc.update("UPDATE notification_push_delivery SET state=? WHERE notification_id=?",state,id);}
    private static LocalDateTime time(Object value) {
        return value instanceof LocalDateTime date?date:((java.sql.Timestamp)value).toLocalDateTime();
    }
    private boolean legacyAudience(Long user,String audience) {
        var active=roles.findActiveRoleNamesByUserId(user);
        boolean provider=active.contains("SERVICE_PROVIDER"),customer=active.contains("CUSTOMER");
        return provider!=customer && Objects.equals(provider?"PROVIDER":"CUSTOMER",audience);
    }
}

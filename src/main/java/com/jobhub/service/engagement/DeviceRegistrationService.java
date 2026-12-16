package com.jobhub.service.engagement;

import com.jobhub.controller.customer.BookingDeviceController.Registration;
import com.jobhub.entity.auth.UserDevice;
import com.jobhub.repository.auth.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.exception.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** One installation moves between accounts; all conflicting token claims are retired atomically. */
@Service @RequiredArgsConstructor
public class DeviceRegistrationService {
    private final UserDeviceRepository devices;
    private final UserRepository users;
    private final PlatformTransactionManager transactions;
    private final UserSessionRepository sessions;
    public Long register(AuthenticatedUser user,Registration in) {
        boolean provider=user.roles().contains("SERVICE_PROVIDER"), customer=user.roles().contains("CUSTOMER");
        String audience=in.app();
        if(audience==null) {
            if(provider==customer)throw new ApiException(HttpStatus.BAD_REQUEST,"DEVICE_AUDIENCE_REQUIRED","Specify the Customer or Provider application");
            audience=provider?"PROVIDER":"CUSTOMER";
        }
        if("PROVIDER".equals(audience)&&!provider||"CUSTOMER".equals(audience)&&!customer)
            throw new ApiException(HttpStatus.FORBIDDEN,"DEVICE_AUDIENCE_FORBIDDEN","Application does not match this account");
        final String app=audience;
        for(int attempt=0;attempt<3;attempt++)try {
            return new TransactionTemplate(transactions).execute(tx -> apply(user,in,app));
        } catch(org.springframework.dao.DataIntegrityViolationException|org.springframework.dao.ConcurrencyFailureException race) {
            if(attempt==2)throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"DEVICE_REGISTRATION_RETRYABLE","Retry the same installation and token");
        }
        throw new IllegalStateException("Unreachable registration retry");
    }
    private Long apply(AuthenticatedUser user,Registration in,String app) {
        users.lockById(user.id()).orElseThrow();
        String key=in.installationId()==null?null:hash(app+":"+in.installationId());
        var matching=devices.findAllByDeviceToken(in.token());
        var installation=key==null?Optional.<UserDevice>empty():devices.findByInstallationKey(key);
        var selected=installation.orElseGet(() -> matching.stream().filter(d -> user.id().equals(d.getUserId())
                && (d.getAppAudience()==null||app.equals(d.getAppAudience()))).findFirst().orElseGet(UserDevice::new));
        // Retire and clear uniqueness claims first. Never expose tokens through response DTOs.
        for(var old:matching)if(!Objects.equals(old,selected)) {old.setStatus("INACTIVE");old.setTokenHash(null);old.setDeviceToken(null);}
        devices.flush();
        selected.setUserId(user.id());selected.setDeviceToken(in.token());selected.setTokenHash(hash(in.token()));
        selected.setPlatform(in.platform());selected.setDeviceName(in.deviceName());selected.setStatus("ACTIVE");
        selected.setAppAudience(app);selected.setNotificationPermission(in.notificationPermission()==null?"UNKNOWN":in.notificationPermission());
        if(key!=null) {selected.setInstallationKey(key);selected.setInstallationId(in.installationId());}
        selected.setLastActiveAt(LocalDateTime.now(ZoneOffset.UTC));devices.saveAndFlush(selected);
        if(user.sessionId()!=null)sessions.findById(user.sessionId()).filter(s -> user.id().equals(s.getUserId())&&s.getRevokedAt()==null)
                .ifPresent(s -> s.setDeviceId(selected.getDeviceId()));
        devices.findAllByUserIdAndStatusOrderByDeviceIdDesc(user.id(),"ACTIVE").stream()
                .filter(d -> !d.getDeviceId().equals(selected.getDeviceId())).skip(9).forEach(d -> d.setStatus("INACTIVE"));
        return selected.getDeviceId();
    }
    private static String hash(String s) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException(e);}
    }
}

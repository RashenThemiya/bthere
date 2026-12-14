package com.jobhub.service.auth;

import com.jobhub.exception.TooManyRequestsException;
import com.jobhub.repository.auth.AuthenticationThrottleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.*;
import java.util.HexFormat;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;

/** Database-backed limits work across instances. Never store plaintext identifiers/IPs in throttle keys. */
@Service @RequiredArgsConstructor
public class AuthenticationLimits {
    private final AuthenticationThrottleRepository rows;
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void reserve(String scope,String identity,int maximum,int seconds) {
        String key=key(scope+":"+identity); rows.ensure(key); var row=rows.lock(key).orElseThrow();
        var now=LocalDateTime.now();
        if(row.getWindowStartedAt()==null || !row.getWindowStartedAt().plusSeconds(seconds).isAfter(now)) {
            row.setWindowStartedAt(now); row.setAttempts(0);
        }
        if(row.getAttempts()>=maximum) throw new TooManyRequestsException("Too many authentication requests; try again later",
                Math.max(1,Duration.between(now,row.getWindowStartedAt().plusSeconds(seconds)).toSeconds()+1),"AUTH_RATE_LIMITED");
        row.setAttempts(row.getAttempts()+1); rows.save(row);
    }
    /** Held until the outer authentication transaction commits; also serializes previously unknown phone numbers. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void lockPhone(String phone) { String key=key("phone-flow:"+phone); rows.ensure(key); rows.lock(key).orElseThrow(); }
    private String key(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
}

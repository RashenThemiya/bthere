package com.jobhub.service.auth;

import com.jobhub.dto.auth.PhoneCredentialsApi.Authorization;
import com.jobhub.entity.auth.*;
import com.jobhub.exception.UnauthorizedException;
import com.jobhub.repository.auth.*;
import com.jobhub.security.RefreshTokenService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;

/** Random bearer grants share the existing hashed verification-token infrastructure; purpose is never client-selectable. */
@Service @RequiredArgsConstructor
public class PhoneCredentialAuthorizations {
    public static final String SETUP="PHONE_PASSWORD_SETUP_AUTH",RESET="PHONE_PASSWORD_RESET_AUTH";
    private final VerificationTokenRepository tokens;
    private final UserRepository users;
    private final RefreshTokenService secrets;
    private final AuthenticationLimits limits;
    @Value("${app.security.phone-password-setup-seconds:300}") private long seconds=300;
    @Transactional
    public Authorization issue(String purpose,User user) {
        tokens.invalidate(purpose,user.getPhoneNumber(),LocalDateTime.now());
        String raw=secrets.generateToken();
        var token=new VerificationToken(); token.setUserId(user.getUserId()); token.setType(purpose);
        token.setDestination(user.getPhoneNumber()); token.setTokenHash(secrets.hash(raw));
        token.setAttemptCount(0); token.setExpiresAt(LocalDateTime.now().plusSeconds(seconds)); tokens.saveAndFlush(token);
        return new Authorization(raw,seconds);
    }
    @Transactional
    public User consume(String purpose,String raw,Long expectedUser) {
        if(raw==null || raw.length()>200) throw invalid();
        // First read locates the flow lock; re-read under that lock before consuming anything.
        var phone=tokens.findAuthorizationDestination(purpose,secrets.hash(raw)).orElseThrow(this::invalid);
        limits.lockPhone(phone);
        var token=tokens.findFirstByTypeAndTokenHash(purpose,secrets.hash(raw)).orElseThrow(this::invalid);
        if(token.getUsedAt()!=null || token.getExpiresAt()==null || !token.getExpiresAt().isAfter(LocalDateTime.now())
                || token.getUserId()==null || expectedUser!=null && !expectedUser.equals(token.getUserId())) throw invalid();
        var user=users.lockById(token.getUserId()).orElseThrow(this::invalid);
        if(!"ACTIVE".equals(user.getStatus()) || !user.isPhoneVerified() || !token.getDestination().equals(user.getPhoneNumber())) throw invalid();
        token.setUsedAt(LocalDateTime.now()); tokens.save(token);
        return user;
    }
    private UnauthorizedException invalid() { return new UnauthorizedException("Authorization is invalid or expired","AUTHORIZATION_INVALID_OR_EXPIRED"); }
}

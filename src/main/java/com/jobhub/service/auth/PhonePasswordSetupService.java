package com.jobhub.service.auth;

import com.jobhub.dto.account.AccountApi.PasswordChanged;
import com.jobhub.dto.auth.PhonePasswordSetupRequest;
import com.jobhub.exception.ApiException;
import com.jobhub.exception.ConflictException;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.auth.UserSessionRepository;
import com.jobhub.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;

@Service @RequiredArgsConstructor
public class PhonePasswordSetupService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.engagement.BusinessNotices notices;
    private final UserRepository users;
    private final UserSessionRepository sessions;
    private final PasswordEncoder passwords;
    private final PhoneCredentialAuthorizations grants;
    private final AuthenticationLimits limits;
    @Value("${app.security.phone-password-setup-seconds:300}")
    private long proofSeconds = 300;

    @Transactional
    public com.jobhub.dto.auth.PhoneCredentialsApi.Authorization authorize(AuthenticatedUser principal) {
        var hint=users.findById(principal.id()).orElseThrow(this::proofRequired);
        if(hint.getPhoneNumber()==null) throw proofRequired();
        limits.lockPhone(hint.getPhoneNumber());
        var user=users.lockById(principal.id()).orElseThrow(this::proofRequired);
        if(user.getPasswordHash()!=null) throw new ConflictException("A password is already set","PASSWORD_ALREADY_SET");
        if(!"ACTIVE".equals(user.getStatus()) || !user.isPhoneVerified() || principal.sessionId()==null) throw proofRequired();
        var now=LocalDateTime.now();
        var session=sessions.lockById(principal.sessionId()).filter(s -> user.getUserId().equals(s.getUserId())
                && s.getRevokedAt()==null && s.getExpiresAt()!=null && s.getExpiresAt().isAfter(now)
                && s.getPhoneOtpVerifiedAt()!=null && !s.getPhoneOtpVerifiedAt().isAfter(now)
                && s.getPhoneOtpVerifiedAt().plusSeconds(proofSeconds).isAfter(now)
                && s.getPhoneOtpSetupAuthorizedAt()==null
                && user.getPhoneNumber().equals(s.getPhoneOtpVerifiedNumber())).orElseThrow(this::proofRequired);
        session.setPhoneOtpSetupAuthorizedAt(now); sessions.save(session);
        return grants.issue(PhoneCredentialAuthorizations.SETUP,user);
    }

    @Transactional
    public PasswordChanged setup(AuthenticatedUser principal, PhonePasswordSetupRequest request) {
        // Serializes initial setup across every session of this user. Never overwrite an existing credential.
        PasswordRules.validate(request.newPassword(),"newPassword");
        var user = grants.consume(PhoneCredentialAuthorizations.SETUP,request.authorizationToken(),principal.id());
        if (!"ACTIVE".equals(user.getStatus())) throw proofRequired();
        if (user.getPasswordHash() != null)
            throw new ConflictException("A password is already set; use the existing password change flow", "PASSWORD_ALREADY_SET");
        if (principal.sessionId() == null || !user.isPhoneVerified() || user.getPhoneNumber() == null)
            throw proofRequired();
        var now = LocalDateTime.now();
        var session = sessions.findById(principal.sessionId()).filter(s -> user.getUserId().equals(s.getUserId())
                && s.getRevokedAt() == null && s.getExpiresAt() != null && s.getExpiresAt().isAfter(now)
                ).orElseThrow(this::proofRequired);
        String password = request.newPassword();
        user.setPasswordHash(passwords.encode(password));
        user.setPasswordChangedAt(now);
        users.save(user);
        var others = sessions.findAllByUserIdAndRevokedAtIsNull(user.getUserId()).stream()
                .filter(s -> !session.getSessionId().equals(s.getSessionId())
                        && s.getExpiresAt() != null && s.getExpiresAt().isAfter(now)).toList();
        others.forEach(s -> s.setRevokedAt(now));
        sessions.saveAll(others);
        if(notices!=null)notices.account(user.getUserId(),"SECURITY_UPDATED","USER",user.getUserId(),"password-setup:"+user.getUserId()+":"+now,java.util.Map.of());
        return new PasswordChanged(now.atZone(ZoneId.systemDefault()).toInstant(), others.size());
    }

    private ApiException proofRequired() {
        return new ApiException(HttpStatus.FORBIDDEN, "RECENT_PHONE_OTP_REQUIRED",
                "Sign in with a fresh phone OTP before setting your initial password");
    }
}

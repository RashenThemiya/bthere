package com.jobhub.service.auth;

import com.jobhub.dto.auth.PhoneCredentialsApi.*;
import com.jobhub.dto.customer.ContactChangeApi.CodeSent;
import com.jobhub.entity.auth.*;
import com.jobhub.exception.*;
import com.jobhub.repository.auth.*;
import com.jobhub.repository.access.UserRoleRepository;
import com.jobhub.security.OtpHashService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;

@Service @RequiredArgsConstructor
public class PhonePasswordRecoveryService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.engagement.BusinessNotices notices;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.engagement.DeviceSessionLifecycle deviceLifecycle;
    public static final String PURPOSE="PHONE_PASSWORD_RECOVERY_OTP";
    private final UserRepository users;
    private final UserRoleRepository roles;
    private final UserSessionRepository sessions;
    private final VerificationTokenRepository tokens;
    private final AuthenticationLimits limits;
    private final PhoneAuthenticationPolicy policy;
    private final OtpHashService hashes;
    private final TextLkSmsService sms;
    private final PhoneCredentialAuthorizations grants;
    private final PasswordEncoder passwords;
    private final SecureRandom random=new SecureRandom();
    @Value("${app.security.otp.expiry-seconds:300}") private long expiry=300;
    @Value("${app.security.otp.resend-seconds:60}") private long cooldown=60;
    @Value("${app.security.otp.max-attempts:5}") private int attempts=5;
    @Value("${app.security.otp.max-per-hour:5}") private int perHour=5;
    @Value("${app.security.otp.max-per-ip-hour:30}") private int ipPerHour=30;
    @Transactional
    public CodeSent request(Phone request,String ip) {
        String phone=policy.validate(request.phoneNumber());
        limits.reserve("otp-phone",phone,perHour,3600);
        if(ip!=null) limits.reserve("otp-ip",ip,ipPerHour,3600);
        limits.lockPhone(phone);
        var now=LocalDateTime.now();
        tokens.findFirstByTypeAndDestinationOrderByCreatedAtDesc(PURPOSE,phone).ifPresent(t -> {
            if(t.getCreatedAt()!=null && t.getCreatedAt().plusSeconds(cooldown).isAfter(now))
                throw new TooManyRequestsException("Please wait before requesting another OTP",
                        Math.max(1,Duration.between(now,t.getCreatedAt().plusSeconds(cooldown)).toSeconds()+1),"OTP_RESEND_TOO_SOON");
        });
        var user=users.findByPhoneNumber(phone).filter(this::eligible).orElse(null);
        String otp=String.format(Locale.ROOT,"%06d",random.nextInt(1_000_000));
        tokens.invalidate(PURPOSE,phone,now); tokens.invalidate(PhoneCredentialAuthorizations.RESET,phone,now);
        var token=new VerificationToken(); token.setType(PURPOSE); token.setDestination(phone);
        token.setUserId(user==null?null:user.getUserId()); token.setTokenHash(hashes.hash(PURPOSE,phone,otp));
        token.setAttemptCount(0); token.setExpiresAt(now.plusSeconds(expiry)); tokens.saveAndFlush(token);
        if(user!=null) sms.sendOtp(phone,otp,expiry);
        // Identical response and cooldown metadata for known and unknown accounts; never creates an account.
        return new CodeSent(phone,expiry,cooldown);
    }
    @Transactional(noRollbackFor=UnauthorizedException.class)
    public Authorization verify(Verify request,String ip) {
        String phone=policy.validate(request.phoneNumber());
        limits.reserve("recovery-verify",phone,20,900);
        if(ip!=null) limits.reserve("recovery-verify-ip",ip,100,900);
        limits.lockPhone(phone);
        var now=LocalDateTime.now();
        var token=tokens.findFirstByTypeAndDestinationAndUsedAtIsNullOrderByCreatedAtDesc(PURPOSE,phone).orElseThrow(this::invalid);
        if(token.getExpiresAt()==null || !token.getExpiresAt().isAfter(now) || token.getAttemptCount()>=attempts) {
            token.setUsedAt(now); tokens.save(token); throw invalid();
        }
        token.setAttemptCount(token.getAttemptCount()+1);
        if(!hashes.matches(token.getTokenHash(),PURPOSE,phone,request.otp())) {
            if(token.getAttemptCount()>=attempts) token.setUsedAt(now);
            tokens.save(token); throw invalid();
        }
        token.setUsedAt(now); tokens.save(token);
        var user=token.getUserId()==null?null:users.lockById(token.getUserId()).filter(u -> phone.equals(u.getPhoneNumber()) && eligible(u)).orElse(null);
        if(user==null) throw invalid();
        return grants.issue(PhoneCredentialAuthorizations.RESET,user);
    }
    @Transactional
    public ResetResult reset(Reset request) {
        PasswordRules.validate(request.newPassword(),"newPassword");
        var user=grants.consume(PhoneCredentialAuthorizations.RESET,request.authorizationToken(),null);
        if(!eligible(user)) throw invalid();
        var now=LocalDateTime.now(); user.setPasswordHash(passwords.encode(request.newPassword())); user.setPasswordChangedAt(now); users.save(user);
        var all=sessions.findAllByUserIdAndRevokedAtIsNull(user.getUserId()); all.forEach(s -> s.setRevokedAt(now)); sessions.saveAll(all);
        if(deviceLifecycle!=null)deviceLifecycle.all(user.getUserId());
        tokens.invalidate(PURPOSE,user.getPhoneNumber(),now);
        tokens.invalidate(PhoneCredentialAuthorizations.RESET,user.getPhoneNumber(),now);
        tokens.invalidate(PhoneCredentialAuthorizations.SETUP,user.getPhoneNumber(),now);
        if(notices!=null)notices.account(user.getUserId(),"SECURITY_UPDATED","USER",user.getUserId(),"password-reset:"+user.getUserId()+":"+now,java.util.Map.of());
        return new ResetResult(now.atZone(ZoneId.systemDefault()).toInstant(),all.size());
    }
    private boolean eligible(User user) {
        var names=roles.findActiveRoleNamesByUserId(user.getUserId());
        return "ACTIVE".equals(user.getStatus()) && user.isPhoneVerified() && user.getPasswordHash()!=null
                && !names.isEmpty() && names.stream().allMatch(n -> Set.of("CUSTOMER","SERVICE_PROVIDER").contains(n));
    }
    private UnauthorizedException invalid() { return new UnauthorizedException("OTP is invalid or expired","OTP_INVALID_OR_EXPIRED"); }
}

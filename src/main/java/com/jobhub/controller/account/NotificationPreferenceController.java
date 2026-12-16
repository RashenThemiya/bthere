package com.jobhub.controller.account;
import com.jobhub.entity.auth.UserCommunicationPreference;
import com.jobhub.repository.auth.*;
import com.jobhub.security.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor @RequestMapping("/api/v1/me/notification-preferences")
public class NotificationPreferenceController {
    private final UserCommunicationPreferenceRepository preferences;
    private final UserRepository users;
    public record Preferences(@NotNull Boolean transactionalPush,@NotNull Boolean marketingPush) {}
    @GetMapping @Transactional(readOnly=true)
    public Preferences get(@AuthenticationPrincipal AuthenticatedUser user) {
        return preferences.findFirstByUserIdOrderByPreferenceId(user.id()).map(p -> new Preferences(p.isTransactionalPush(),p.isMarketingPush())).orElse(new Preferences(true,false));
    }
    @PutMapping @Transactional
    public Preferences put(@AuthenticationPrincipal AuthenticatedUser user,@Valid @RequestBody Preferences input) {
        users.lockById(user.id()).orElseThrow();
        var p=preferences.findFirstByUserIdOrderByPreferenceId(user.id()).orElseGet(UserCommunicationPreference::new);
        p.setUserId(user.id());p.setTransactionalPush(input.transactionalPush());p.setMarketingPush(input.marketingPush());preferences.save(p);
        return input;
    }
}

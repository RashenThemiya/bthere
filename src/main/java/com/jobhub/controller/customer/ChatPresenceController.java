package com.jobhub.controller.customer;

import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.chat.ChatPresenceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Foreground heartbeat and background report for chat presence, shared by the Customer and Provider apps. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/me/presence")
public class ChatPresenceController {
    private final ChatPresenceService presence;

    public record Report(@NotBlank @Pattern(regexp = "FOREGROUND|BACKGROUND") String state,
                         @Pattern(regexp = "CUSTOMER|PROVIDER") String app) {}

    @PostMapping
    public ChatPresenceService.Reported report(@AuthenticationPrincipal AuthenticatedUser user,
                                               @Valid @RequestBody Report input) {
        return presence.report(user, input.app(), input.state());
    }
}

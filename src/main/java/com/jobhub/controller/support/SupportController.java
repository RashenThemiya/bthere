package com.jobhub.controller.support;

import com.jobhub.dto.support.SupportApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.support.HelpCenterService;
import com.jobhub.service.support.SupportTicketService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Help & Support for the signed-in customer or provider. See docs/HELP_PRIVACY_SECURITY_API.md. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/me")
@PreAuthorize("hasAnyRole('CUSTOMER','SERVICE_PROVIDER')")
public class SupportController {
    private final HelpCenterService help;
    private final SupportTicketService tickets;

    @GetMapping("/help")
    public Help help(@AuthenticationPrincipal AuthenticatedUser user, @RequestParam(required = false) Long marketId,
                     @RequestParam(required = false) String lang, @RequestParam(required = false) String audience) {
        return help.help(user, marketId, lang, audience);
    }

    @PostMapping("/support/tickets")
    @ResponseStatus(HttpStatus.CREATED)
    public Ticket create(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody NewTicket in,
                         @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return tickets.create(user, in, idempotencyKey);
    }

    @GetMapping("/support/tickets")
    public TicketPage list(@AuthenticationPrincipal AuthenticatedUser user, @RequestParam(required = false) List<String> status,
                           @RequestParam(required = false) Integer limit, @RequestParam(required = false) String cursor) {
        return tickets.list(user.id(), status, limit, cursor);
    }

    @GetMapping("/support/tickets/{ticketId}")
    public Ticket get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long ticketId) {
        return tickets.get(user.id(), ticketId);
    }

    @PostMapping("/support/tickets/{ticketId}/messages")
    public Ticket reply(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long ticketId,
                        @Valid @RequestBody NewMessage in) {
        return tickets.reply(user.id(), ticketId, in);
    }

    @PostMapping("/support/tickets/{ticketId}/close")
    public Ticket close(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long ticketId) {
        return tickets.close(user.id(), ticketId);
    }
}

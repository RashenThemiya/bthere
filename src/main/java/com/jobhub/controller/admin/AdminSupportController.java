package com.jobhub.controller.admin;

import com.jobhub.dto.support.SupportApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.support.HelpCenterService;
import com.jobhub.service.support.SupportTicketService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Support desk: answer support requests and maintain FAQs / support contacts. */
@RestController
@RequiredArgsConstructor
@Validated
@RequestMapping("/api/v1/admin/support")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','SUPPORT_ADMIN')")
public class AdminSupportController {
    private final SupportTicketService tickets;
    private final HelpCenterService help;

    @GetMapping("/tickets")
    public Page<AdminTicket> tickets(@RequestParam(required = false) List<String> status,
                                     @RequestParam(required = false) String audience,
                                     @RequestParam(required = false) Long marketId,
                                     @RequestParam(required = false) Long userId,
                                     @RequestParam(defaultValue = "0") @Min(0) int page,
                                     @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return tickets.adminList(status, audience, marketId, userId, page, size);
    }

    @GetMapping("/tickets/{ticketId}")
    public AdminTicket ticket(@PathVariable Long ticketId) {
        return tickets.adminGet(ticketId);
    }

    @PostMapping("/tickets/{ticketId}/replies")
    public AdminTicket reply(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long ticketId,
                             @Valid @RequestBody AdminReply in) {
        return tickets.adminReply(admin.id(), ticketId, in);
    }

    @PutMapping("/tickets/{ticketId}/status")
    public AdminTicket status(@PathVariable Long ticketId, @Valid @RequestBody AdminStatus in) {
        return tickets.adminStatus(ticketId, in.status());
    }

    @GetMapping("/faqs")
    public Page<AdminFaq> faqs(@RequestParam(required = false) Long marketId, @RequestParam(required = false) String language,
                               @RequestParam(required = false) String audience, @RequestParam(required = false) String status,
                               @RequestParam(defaultValue = "0") @Min(0) int page,
                               @RequestParam(defaultValue = "50") @Min(1) @Max(200) int size) {
        return help.listFaqs(marketId, language, audience, status, page, size);
    }

    @PostMapping("/faqs")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminFaq createFaq(@Valid @RequestBody FaqWrite in) {
        return help.createFaq(in);
    }

    @PutMapping("/faqs/{faqId}")
    public AdminFaq updateFaq(@PathVariable Long faqId, @Valid @RequestBody FaqWrite in) {
        return help.updateFaq(faqId, in);
    }

    @DeleteMapping("/faqs/{faqId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteFaq(@PathVariable Long faqId) {
        help.deleteFaq(faqId);
    }

    @GetMapping("/contacts")
    public List<AdminContact> contacts(@RequestParam(required = false) Long marketId, @RequestParam(required = false) String status) {
        return help.listContacts(marketId, status);
    }

    @PostMapping("/contacts")
    @ResponseStatus(HttpStatus.CREATED)
    public AdminContact createContact(@Valid @RequestBody ContactWrite in) {
        return help.createContact(in);
    }

    @PutMapping("/contacts/{contactId}")
    public AdminContact updateContact(@PathVariable Long contactId, @Valid @RequestBody ContactWrite in) {
        return help.updateContact(contactId, in);
    }

    @DeleteMapping("/contacts/{contactId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteContact(@PathVariable Long contactId) {
        help.deleteContact(contactId);
    }
}

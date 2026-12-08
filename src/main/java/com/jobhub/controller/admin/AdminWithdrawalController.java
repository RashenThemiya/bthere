package com.jobhub.controller.admin;

import com.jobhub.dto.customer.WithdrawalsApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.finance.WithdrawalService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * Finance payout queue: withdrawals waiting for a bank transfer. The admin transfers the money from the company bank
 * account, then marks the withdrawal paid with the bank reference, or rejects it (the money goes back to the wallet).
 * See docs/WITHDRAWALS_API.md.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/withdrawals")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','FINANCE_ADMIN')")
public class AdminWithdrawalController {
    private final WithdrawalService withdrawals;

    /** status PROCESSING (default, oldest first), PAID or REJECTED (newest first). */
    @GetMapping
    public Page<AdminItem> queue(@RequestParam(required = false) String status,
                                 @RequestParam(defaultValue = "0") int page,
                                 @RequestParam(defaultValue = "20") int size) {
        return withdrawals.queue(status, page, size);
    }

    /** Includes the full account number to transfer to; every call is audited. */
    @GetMapping("/{withdrawalId}")
    public AdminDetail detail(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long withdrawalId) {
        return withdrawals.detail(user.id(), withdrawalId);
    }

    @PostMapping("/{withdrawalId}/paid")
    public AdminItem paid(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long withdrawalId,
                          @RequestBody MarkPaid input) {
        return withdrawals.markPaid(user.id(), withdrawalId, input);
    }

    @PostMapping("/{withdrawalId}/reject")
    public AdminItem reject(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long withdrawalId,
                            @RequestBody Reject input) {
        return withdrawals.reject(user.id(), withdrawalId, input);
    }
}

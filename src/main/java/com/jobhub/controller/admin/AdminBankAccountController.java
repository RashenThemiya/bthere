package com.jobhub.controller.admin;

import com.jobhub.dto.customer.BankAccountApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.finance.BankAccountService;
import com.jobhub.service.finance.BankCatalogService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Payout bank catalog and bank account verification. See docs/BANK_ACCOUNTS_API.md. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','FINANCE_ADMIN')")
public class AdminBankAccountController {
    private final BankCatalogService catalog;
    private final BankAccountService accounts;

    // ---------- catalog ----------

    @GetMapping("/banks")
    public List<BankView> banks(@RequestParam(required = false) String countryCode) {
        return catalog.banks(countryCode);
    }

    @PostMapping("/banks")
    @ResponseStatus(HttpStatus.CREATED)
    public BankView createBank(@AuthenticationPrincipal AuthenticatedUser user, @RequestBody BankInput input) {
        return catalog.createBank(user.id(), input);
    }

    @PutMapping("/banks/{bankId}")
    public BankView updateBank(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long bankId,
                               @RequestBody BankInput input) {
        return catalog.updateBank(user.id(), bankId, input);
    }

    @GetMapping("/banks/{bankId}/branches")
    public List<BranchView> branches(@PathVariable Long bankId) {
        return catalog.branches(bankId);
    }

    @PostMapping("/banks/{bankId}/branches")
    @ResponseStatus(HttpStatus.CREATED)
    public BranchView createBranch(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long bankId,
                                   @RequestBody BranchInput input) {
        return catalog.createBranch(user.id(), bankId, input);
    }

    @PutMapping("/banks/{bankId}/branches/{branchId}")
    public BranchView updateBranch(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long bankId,
                                   @PathVariable Long branchId, @RequestBody BranchInput input) {
        return catalog.updateBranch(user.id(), bankId, branchId, input);
    }

    /** Body: CSV rows code,name[,city] with an optional header, sent as text/csv or text/plain. */
    @PostMapping(value = "/banks/{bankId}/branches/import", consumes = {"text/csv", "text/plain"})
    public ImportResult importBranches(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long bankId,
                                       @RequestBody String csv) {
        return catalog.importBranches(user.id(), bankId, csv);
    }

    /**
     * Whole bank catalog from the bank sheet saved as CSV: header bankName,bankCode,bankActive,branchName,branchCode,
     * swiftCode,branchActive (optional city). Creates or updates banks and branches of countryCode (default LK).
     */
    @PostMapping(value = "/banks/import", consumes = {"text/csv", "text/plain"})
    public CatalogImportResult importCatalog(@AuthenticationPrincipal AuthenticatedUser user,
                                             @RequestParam(required = false) String countryCode, @RequestBody String csv) {
        return catalog.importCatalog(user.id(), countryCode, csv);
    }

    // ---------- verification ----------

    @GetMapping("/bank-accounts")
    public Page<AdminItem> queue(@RequestParam(required = false) String status,
                                 @RequestParam(defaultValue = "0") int page,
                                 @RequestParam(defaultValue = "20") int size) {
        return accounts.queue(status, page, size);
    }

    /** Support lookup of one account number across users (by fingerprint, nothing decrypted); audited. */
    @GetMapping("/bank-accounts/search")
    public java.util.List<AdminItem> search(@AuthenticationPrincipal AuthenticatedUser user,
                                            @RequestParam Long marketId, @RequestParam(required = false) Long bankId,
                                            @RequestParam(required = false) String swiftCode,
                                            @RequestParam(required = false) String bankName,
                                            @RequestParam String accountNumber) {
        return accounts.search(user.id(), marketId, bankId, swiftCode, bankName, accountNumber);
    }

    /** Includes the full account number; every call is audited. */
    @GetMapping("/bank-accounts/{methodId}")
    public AdminDetail detail(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long methodId) {
        return accounts.detail(user.id(), methodId);
    }

    @PostMapping("/bank-accounts/{methodId}/verify")
    public AdminItem verify(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long methodId) {
        return accounts.verify(user.id(), methodId);
    }

    @PostMapping("/bank-accounts/{methodId}/reject")
    public AdminItem reject(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long methodId,
                            @RequestBody Reject input) {
        return accounts.reject(user.id(), methodId, input);
    }
}

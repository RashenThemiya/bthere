package com.jobhub.service.finance;

import com.jobhub.dto.customer.BankAccountApi.*;
import com.jobhub.dto.customer.GatewayApi.Method;
import com.jobhub.entity.finance.Bank;
import com.jobhub.entity.finance.BankAccountDetail;
import com.jobhub.entity.finance.BankBranch;
import com.jobhub.entity.finance.PaymentInstrument;
import com.jobhub.entity.market.Market;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.finance.*;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.service.audit.AuditService;
import com.jobhub.service.upload.S3PrivateDocumentService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Real payout bank accounts: one per user, submitted by the user and verified by a finance admin. Stored as a
 * BANK_TRANSFER {@link PaymentInstrument} plus an encrypted {@link BankAccountDetail}. The full account number is only
 * ever returned to a SUPER_ADMIN/FINANCE_ADMIN reviewer, and every such read is audited.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class BankAccountService {
    public static final String PROVIDER = "BANK_TRANSFER";
    public static final String TYPE = "BANK_ACCOUNT";
    public static final String PENDING = "PENDING_VERIFICATION";
    public static final String VERIFIED = "VERIFIED";
    public static final String REJECTED = "REJECTED";
    static final Set<String> ACTIVE_REGISTRATIONS = Set.of(PENDING, VERIFIED);
    static final int HOLDER_MIN = 2, HOLDER_MAX = 100, REASON_MIN = 3, REASON_MAX = 500;
    static final String HOLDER_PATTERN = "^[\\p{L}\\p{M}][\\p{L}\\p{M} .'-]*$";
    private static final Pattern HOLDER = Pattern.compile(HOLDER_PATTERN);
    private static final Pattern DIGITS = Pattern.compile("\\d+");
    /** Typed (unlisted) bank: letters and digits, so IBANs work too. */
    private static final Pattern MANUAL_ACCOUNT = Pattern.compile("[A-Z0-9]{4,34}");
    private static final Pattern SWIFT = Pattern.compile("[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?");
    static final int BANK_NAME_MAX = 100, BRANCH_NAME_MAX = 150;
    static final String INVALID = "BANK_ACCOUNT_INVALID";

    private final PaymentInstrumentRepository instruments;
    private final BankAccountDetailRepository details;
    private final BankRepository banks;
    private final BankBranchRepository branches;
    private final MarketRepository markets;
    private final UserRepository users;
    private final GatewayIntentRepository intents;
    private final BankAccountCipher cipher;
    private final AuditService audit;
    private final S3PrivateDocumentService documents;

    // ---------- user ----------

    public Form form(Long marketId) {
        Market market = market(marketId);
        String currency = supportedCurrency(market);
        List<Bank> active = banks.findAllByCountryCodeAndStatusOrderByDisplayOrderAscNameAsc(market.getCountryCode(), "ACTIVE");
        Map<Long, Long> branchCounts = activeBranchCounts(active.stream().map(Bank::getBankId).toList());
        // A bank that needs a branch but has none loaded cannot be completed, so it is not offered.
        List<BankOption> options = active.stream()
                .filter(b -> !b.isBranchRequired() || branchCounts.getOrDefault(b.getBankId(), 0L) > 0)
                .map(b -> new BankOption(b.getBankId(), b.getCode(), b.getName(), b.isBranchRequired(),
                        b.getAccountNumberMinLength(), b.getAccountNumberMaxLength()))
                .toList();
        List<FieldRule> fields = List.of(
                new FieldRule("accountHolderName", true, HOLDER_MIN, HOLDER_MAX, HOLDER_PATTERN,
                        "Name exactly as on the bank account. Letters, spaces, . ' - only"),
                new FieldRule("bankId", false, null, null, null, "One of banks[].bankId. Leave out and send bankName when the bank is not listed"),
                new FieldRule("bankName", false, 2, BANK_NAME_MAX, null, "Only when the bank is not listed: the bank's name"),
                new FieldRule("branchName", false, null, BRANCH_NAME_MAX, null, "Only with bankName: the branch, if the bank has branches"),
                new FieldRule("swiftCode", false, 8, 11, "^[A-Za-z]{6}[A-Za-z0-9]{2}([A-Za-z0-9]{3})?$", "Only with bankName: SWIFT/BIC, optional"),
                new FieldRule("branchId", false, null, null, null,
                        "Required when the selected bank has branchRequired = true; from GET /banks/{bankId}/branches"),
                new FieldRule("accountNumber", true, null, null, "^[0-9 -]+$",
                        "Digits only after removing spaces and '-'; length per bank (banks[].accountNumberMinLength..MaxLength). "
                                + "With bankName: 4-34 letters or digits (IBAN allowed)"),
                new FieldRule("proofDocumentKey", true, null, null, null,
                        "Photo of the passbook first page or a bank statement showing the name and account number. "
                                + "Upload it with POST /api/v1/uploads/documents (PDF, JPG, PNG or WebP) and send the returned key"));
        return new Form(market.getMarketId(), market.getCountryCode(), currency, fields, options, true);
    }

    public List<BranchOption> branches(Long bankId, String query) {
        Bank bank = banks.findById(bankId).filter(b -> "ACTIVE".equals(b.getStatus()))
                .orElseThrow(() -> new ResourceNotFoundException("Bank not found", "BANK_NOT_SUPPORTED"));
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        return branches.findAllByBankIdAndStatusOrderByNameAscCodeAsc(bank.getBankId(), "ACTIVE").stream()
                .filter(b -> q.isEmpty() || b.getName().toLowerCase(Locale.ROOT).contains(q)
                        || b.getCode().toLowerCase(Locale.ROOT).startsWith(q)
                        || b.getCity() != null && b.getCity().toLowerCase(Locale.ROOT).contains(q))
                .map(b -> new BranchOption(b.getBranchId(), b.getCode(), b.getName(), b.getCity()))
                .toList();
    }

    @Transactional
    public Method register(Long userId, Register input) { return save(userId, null, input); }

    /**
     * Changes a registration that is still waiting for verification (any field, including the account number). It stays
     * PENDING_VERIFICATION with the same methodId and goes back to the end of the review queue. Verified or rejected
     * accounts cannot be edited: remove a verified one, or add a rejected one again.
     */
    @Transactional
    public Method update(Long userId, Long methodId, Register input) {
        if (methodId == null) throw new ResourceNotFoundException("Bank account not found", "PAYMENT_METHOD_NOT_FOUND");
        return save(userId, methodId, input);
    }

    private Method save(Long userId, Long editMethodId, Register input) {
        if (input == null) throw invalid(Map.of("accountNumber", "Bank account details are required"));
        Map<String, String> errors = new LinkedHashMap<>();
        Market market = null;
        String currency = null;
        if (input.marketId() == null) {
            errors.put("marketId", "Select a market");
        } else {
            market = markets.findById(input.marketId()).filter(m -> "ACTIVE".equals(m.getStatus())).orElse(null);
            if (market == null) errors.put("marketId", "Market is not available");
            else {
                try {
                    currency = WalletService.currency(market.getDefaultCurrency());
                } catch (IllegalArgumentException e) {
                    errors.put("marketId", "Bank accounts are not supported in this market yet");
                }
            }
        }
        Bank bank = null;
        boolean manual = input.bankId() == null;
        String manualBank = null, manualBranch = null, manualSwift = null;
        if (manual) {
            manualBank = clean(input.bankName());
            manualBranch = clean(input.branchName());
            manualSwift = clean(input.swiftCode());
            if (manualBank == null) errors.put("bankId", "Select a bank, or type its name if it is not listed");
            else if (manualBank.length() < 2 || manualBank.length() > BANK_NAME_MAX)
                errors.put("bankName", "Bank name must be 2-" + BANK_NAME_MAX + " characters");
            if (manualBranch != null && manualBranch.length() > BRANCH_NAME_MAX)
                errors.put("branchName", "Branch name must be at most " + BRANCH_NAME_MAX + " characters");
            if (manualSwift != null) {
                manualSwift = manualSwift.replace(" ", "").toUpperCase(Locale.ROOT);
                if (!SWIFT.matcher(manualSwift).matches()) errors.put("swiftCode", "SWIFT code must be 8 or 11 letters or digits");
            }
            if (input.branchId() != null) errors.put("branchId", "Send branchName instead of branchId for a bank that is not listed");
        } else if (input.bankName() != null && !input.bankName().isBlank()) {
            errors.put("bankName", "Send either bankId or bankName, not both");
        } else if (market != null) {
            String country = market.getCountryCode();
            bank = banks.findById(input.bankId())
                    .filter(b -> "ACTIVE".equals(b.getStatus()) && country.equals(b.getCountryCode())).orElse(null);
            if (bank == null) {
                throw new InvalidFieldsException("This bank is not supported for payouts", "BANK_NOT_SUPPORTED",
                        Map.of("bankId", "This bank is not supported for payouts"));
            }
        }
        String holder = holderName(input.accountHolderName(), errors);
        BankBranch branch = bank == null ? null : branch(bank, input.branchId(), errors);
        String accountNumber = manual ? manualAccountNumber(input.accountNumber(), errors) : accountNumber(input.accountNumber(), bank, errors);
        // On edit, an omitted, null or blank proofDocumentKey keeps the proof already on file (checked below, after
        // ownership). A sent key is validated exactly as on add and replaces it.
        boolean keepProof = editMethodId != null
                && (input.proofDocumentKey() == null || input.proofDocumentKey().isBlank());
        ProofFile proof = keepProof ? null : proof(userId, input.proofDocumentKey(), errors);
        if (!errors.isEmpty()) throw invalid(errors);

        lockUser(userId);
        PaymentInstrument existing = instruments.findByUserIdAndProviderAndType(userId, PROVIDER, TYPE).orElse(null);
        if (editMethodId != null) {
            if (existing == null || !editMethodId.equals(existing.getMethodId()))
                throw new ResourceNotFoundException("Bank account not found", "PAYMENT_METHOD_NOT_FOUND");
            if (!PENDING.equals(existing.getStatus()))
                throw new ConflictException(VERIFIED.equals(existing.getStatus())
                        ? "A verified bank account cannot be changed. Remove it and add the new account"
                        : "This bank account was rejected; add it again", "BANK_ACCOUNT_NOT_EDITABLE");
            if (keepProof) {
                BankAccountDetail current = details.findById(editMethodId).orElse(null);
                if (current == null || current.getProofDocumentKey() == null) {
                    throw invalid(Map.of("proofDocumentKey",
                            "Upload a photo of your passbook's first page or a bank statement (PDF, JPG, PNG or WebP)"));
                }
                proof = new ProofFile(current.getProofDocumentKey(), current.getProofContentType());
            }
        } else if (existing != null && ACTIVE_REGISTRATIONS.contains(existing.getStatus())) {
            throw new ConflictException("You already have a bank account. Remove it before adding another one",
                    "BANK_ACCOUNT_ALREADY_EXISTS");
        }
        // A typed bank is identified by its SWIFT bank part, else its normalised name.
        String bankKey = bankKey(bank, manualSwift, manualBank);
        String fingerprint = cipher.fingerprint(market.getCountryCode(), bankKey, accountNumber);
        String bankLabel = manual ? manualBank : bank.getName();
        // Only a VERIFIED account blocks others: a wrong pending registration must not lock out the real owner.
        // Both wait for review; verifying one rejects the others (see verify).
        if (details.existsForOtherUser(fingerprint, userId, Set.of(VERIFIED))) {
            throw new ConflictException("This bank account cannot be added. Contact support if it belongs to you",
                    "BANK_ACCOUNT_DUPLICATE");
        }
        String last4 = accountNumber.substring(accountNumber.length() - 4);
        // A rejected registration is replaced in place, keeping its methodId.
        PaymentInstrument method = existing != null ? existing : new PaymentInstrument();
        method.setUserId(userId);
        method.setProvider(PROVIDER);
        method.setType(TYPE);
        method.setBrand(null);
        method.setDisplayLabel(label(bankLabel, last4));
        method.setStatus(PENDING);
        method = instruments.save(method);
        BankAccountDetail detail = details.findById(method.getMethodId()).orElseGet(BankAccountDetail::new);
        detail.setMethodId(method.getMethodId());
        detail.setMarketId(market.getMarketId());
        detail.setCountryCode(market.getCountryCode());
        detail.setCurrencyCode(currency);
        detail.setBankId(manual ? null : bank.getBankId());
        detail.setManualBankName(manualBank);
        detail.setManualBranchName(manualBranch);
        detail.setManualSwiftCode(manualSwift);
        detail.setBranchId(branch == null ? null : branch.getBranchId());
        detail.setAccountHolderName(holder);
        detail.setAccountNumberCiphertext(cipher.encrypt(userId, accountNumber));
        detail.setAccountNumberLast4(last4);
        detail.setAccountNumberFingerprint(fingerprint);
        detail.setSubmittedAt(Instant.now());
        detail.setReviewedByUserId(null);
        detail.setReviewedAt(null);
        detail.setRejectionReason(null);
        detail.setProofDocumentKey(proof.key());
        detail.setProofContentType(proof.contentType());
        details.save(detail);
        audit.record(userId, editMethodId != null ? "BANK_ACCOUNT_EDITED"
                        : existing == null ? "BANK_ACCOUNT_SUBMITTED" : "BANK_ACCOUNT_RESUBMITTED",
                "PAYMENT_INSTRUMENT", method.getMethodId(), null, safe(detail, bankKey));
        return methods(List.of(method)).get(0);
    }

    /**
     * A short-lived signed link to the owner's own bank proof, without exposing the storage key. 404 when the method is
     * not this user's bank account or has no proof.
     */
    public Proof ownerProof(Long userId, Long methodId) {
        PaymentInstrument method = methodId == null ? null : instruments.findById(methodId)
                .filter(m -> userId.equals(m.getUserId()) && PROVIDER.equals(m.getProvider()) && TYPE.equals(m.getType()))
                .orElse(null);
        BankAccountDetail detail = method == null ? null : details.findById(methodId).orElse(null);
        if (detail == null || detail.getProofDocumentKey() == null)
            throw new ResourceNotFoundException("Bank account proof not found", "BANK_ACCOUNT_PROOF_NOT_FOUND");
        var link = documents.adminViewUrl(detail.getProofDocumentKey());
        return new Proof(detail.getProofContentType(), link.url(), link.expiresAt());
    }

    /** Methods for BANK_TRANSFER rows, with masked summaries loaded in a fixed number of queries. */
    public List<Method> methods(List<PaymentInstrument> rows) { return methods(rows, null); }

    /**
     * The owner's own bank accounts with the full account number added (decrypted for this user only). Rows of any
     * other user keep only the masked number.
     */
    public List<Method> ownerMethods(Long ownerId, List<PaymentInstrument> rows) { return methods(rows, ownerId); }

    private List<Method> methods(List<PaymentInstrument> rows, Long ownerId) {
        if (rows.isEmpty()) return List.of();
        Map<Long, Summary> masked = summaries(rows);
        Map<Long, Summary> summaries = ownerId == null ? masked : withFullNumbers(ownerId, rows, masked);
        boolean withdrawals = withdrawalsEnabled();
        return rows.stream().map(m -> new Method(m.getMethodId(), m.getType(), m.getDisplayLabel(), null, m.getStatus(),
                withdrawals && VERIFIED.equals(m.getStatus()), summaries.get(m.getMethodId()))).toList();
    }

    /** Throws unless this BANK_TRANSFER method can receive a withdrawal in currency. */
    public void requireWithdrawable(PaymentInstrument method, String currency) {
        if (!VERIFIED.equals(method.getStatus())) {
            throw new ConflictException(REJECTED.equals(method.getStatus())
                    ? "This bank account was rejected; add a new one" : "This bank account is not verified yet",
                    "BANK_ACCOUNT_NOT_VERIFIED");
        }
        BankAccountDetail detail = details.findById(method.getMethodId())
                .orElseThrow(() -> new ResourceNotFoundException("Verified payment method not found", "PAYMENT_METHOD_NOT_FOUND"));
        if (!detail.getCurrencyCode().equals(currency)) {
            throw new ConflictException("This bank account receives " + detail.getCurrencyCode() + " only",
                    "BANK_ACCOUNT_CURRENCY_MISMATCH");
        }
    }

    @Transactional
    public void deleteDetail(Long methodId) {
        details.findById(methodId).ifPresent(details::delete);
    }

    // ---------- admin review ----------

    public Page<AdminItem> queue(String status, int page, int size) {
        String wanted = status == null || status.isBlank() ? PENDING : status.trim().toUpperCase(Locale.ROOT);
        if (!Set.of(PENDING, VERIFIED, REJECTED).contains(wanted)) {
            throw new IllegalArgumentException("status must be PENDING_VERIFICATION, VERIFIED or REJECTED");
        }
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("page >= 0 and size 1-100 are required");
        Page<BankAccountDetail> found = details.findAllByInstrumentStatus(wanted, PageRequest.of(page, size));
        Map<Long, PaymentInstrument> byId = instruments.findAllByMethodIdIn(
                found.getContent().stream().map(BankAccountDetail::getMethodId).toList()).stream()
                .collect(Collectors.toMap(PaymentInstrument::getMethodId, m -> m));
        Map<Long, Summary> summaries = summaries(found.getContent(), byId);
        return found.map(d -> {
            PaymentInstrument m = byId.get(d.getMethodId());
            return new AdminItem(d.getMethodId(), m == null ? null : m.getUserId(), m == null ? null : m.getStatus(),
                    summaries.get(d.getMethodId()));
        });
    }

    @Transactional
    public AdminDetail detail(Long adminId, Long methodId) {
        PaymentInstrument method = bankMethod(methodId);
        BankAccountDetail detail = detailOf(methodId);
        String accountNumber = cipher.decrypt(method.getUserId(), detail.getAccountNumberCiphertext());
        List<Long> others = details.findAllByAccountNumberFingerprint(detail.getAccountNumberFingerprint()).stream()
                .map(BankAccountDetail::getMethodId).filter(id -> !id.equals(methodId)).sorted().toList();
        Proof proof = null;
        if (detail.getProofDocumentKey() != null) {
            var link = documents.adminViewUrl(detail.getProofDocumentKey());
            proof = new Proof(detail.getProofContentType(), link.url(), link.expiresAt());
        }
        audit.record(adminId, "BANK_ACCOUNT_VIEWED", "PAYMENT_INSTRUMENT", methodId, null,
                Map.of("ownerUserId", method.getUserId()));
        return new AdminDetail(methodId, method.getUserId(), method.getStatus(),
                summaries(List.of(detail), Map.of(methodId, method)).get(methodId), accountNumber, others, proof);
    }

    @Transactional
    public AdminItem verify(Long adminId, Long methodId) {
        PaymentInstrument method = lockedBankMethod(methodId);
        if (!PENDING.equals(method.getStatus())) {
            throw new ConflictException("Only a bank account waiting for verification can be verified",
                    "BANK_ACCOUNT_NOT_PENDING");
        }
        BankAccountDetail detail = detailOf(methodId);
        if (detail.getProofDocumentKey() == null) {
            throw new ConflictException("No bank statement or passbook photo was uploaded. Reject it so the user adds "
                    + "the account again with proof", "BANK_ACCOUNT_PROOF_MISSING");
        }
        if (details.existsForOtherUser(detail.getAccountNumberFingerprint(), method.getUserId(), Set.of(VERIFIED))) {
            throw new ConflictException("The same bank account is already verified for another user",
                    "BANK_ACCOUNT_DUPLICATE");
        }
        AdminItem verified = review(adminId, method, detail, VERIFIED, null);
        // The account now belongs to this user: other users' pending registrations of the same number are rejected.
        for (BankAccountDetail other : details.findAllByAccountNumberFingerprint(detail.getAccountNumberFingerprint())) {
            if (other.getMethodId().equals(methodId)) continue;
            PaymentInstrument m = instruments.findById(other.getMethodId()).orElse(null);
            if (m == null || m.getUserId().equals(method.getUserId()) || !PENDING.equals(m.getStatus())) continue;
            review(adminId, m, other, REJECTED, VERIFIED_ELSEWHERE);
        }
        return verified;
    }

    static final String VERIFIED_ELSEWHERE = "This bank account was verified for another user. Contact support if it belongs to you";

    /**
     * Support search: registrations of one account number, found through the same fingerprint used for the duplicate
     * check (nothing is decrypted). Give bankId for a listed bank, otherwise swiftCode or bankName. Audited.
     */
    @Transactional
    public List<AdminItem> search(Long adminId, Long marketId, Long bankId, String swiftCode, String bankName, String accountNumber) {
        Map<String, String> errors = new LinkedHashMap<>();
        Market market = marketId == null ? null : markets.findById(marketId).orElse(null);
        if (market == null) errors.put("marketId", "Select a market");
        Bank bank = bankId == null ? null : banks.findById(bankId).orElse(null);
        if (bankId != null && bank == null) errors.put("bankId", "Bank not found");
        String swift = clean(swiftCode), name = clean(bankName);
        if (swift != null) swift = swift.replace(" ", "").toUpperCase(Locale.ROOT);
        if (bankId == null && name == null && (swift == null || !SWIFT.matcher(swift).matches()))
            errors.put("bankId", "Give bankId, or swiftCode or bankName for a bank that is not listed");
        String number = bank != null ? accountNumber(accountNumber, bank, errors) : manualAccountNumber(accountNumber, errors);
        if (!errors.isEmpty()) throw invalid(errors);
        String fingerprint = cipher.fingerprint(market.getCountryCode(), bankKey(bank, swift, name), number);
        List<BankAccountDetail> found = details.findAllByAccountNumberFingerprint(fingerprint);
        Map<Long, PaymentInstrument> byId = instruments.findAllByMethodIdIn(
                found.stream().map(BankAccountDetail::getMethodId).toList()).stream()
                .collect(Collectors.toMap(PaymentInstrument::getMethodId, m -> m));
        Map<Long, Summary> summaries = summaries(found, byId);
        audit.record(adminId, "BANK_ACCOUNT_SEARCHED", "PAYMENT_INSTRUMENT", null, null,
                Map.of("matches", found.size(), "last4", number.substring(number.length() - 4)));
        return found.stream().sorted(Comparator.comparing(BankAccountDetail::getMethodId)).map(d -> {
            PaymentInstrument m = byId.get(d.getMethodId());
            return new AdminItem(d.getMethodId(), m == null ? null : m.getUserId(), m == null ? null : m.getStatus(),
                    summaries.get(d.getMethodId()));
        }).toList();
    }

    /** A listed bank by its code; a typed bank by its SWIFT bank part, else its normalised name. */
    static String bankKey(Bank bank, String swift, String name) {
        if (bank != null) return bank.getCode();
        return swift != null ? "SWIFT:" + swift.substring(0, 6)
                : "NAME:" + name.toUpperCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    @Transactional
    public AdminItem reject(Long adminId, Long methodId, Reject input) {
        String reason = input == null || input.reason() == null ? "" : input.reason().trim();
        if (reason.length() < REASON_MIN || reason.length() > REASON_MAX) {
            throw invalid(Map.of("reason", "Reason must be " + REASON_MIN + "-" + REASON_MAX + " characters"));
        }
        PaymentInstrument method = lockedBankMethod(methodId);
        if (!ACTIVE_REGISTRATIONS.contains(method.getStatus())) {
            throw new ConflictException("This bank account is already rejected", "BANK_ACCOUNT_NOT_PENDING");
        }
        if (intents.existsByMethodIdAndStatus(methodId, "PENDING")) {
            throw new ConflictException("Payment method is used by a pending payment", "PAYMENT_METHOD_IN_USE");
        }
        return review(adminId, method, detailOf(methodId), REJECTED, reason);
    }

    private AdminItem review(Long adminId, PaymentInstrument method, BankAccountDetail detail, String status, String reason) {
        String before = method.getStatus();
        method.setStatus(status);
        instruments.save(method);
        detail.setReviewedByUserId(adminId);
        detail.setReviewedAt(Instant.now());
        detail.setRejectionReason(reason);
        details.save(detail);
        audit.record(adminId, VERIFIED.equals(status) ? "BANK_ACCOUNT_VERIFIED" : "BANK_ACCOUNT_REJECTED",
                "PAYMENT_INSTRUMENT", method.getMethodId(), Map.of("status", before),
                reason == null ? Map.of("status", status) : Map.of("status", status, "reason", reason));
        return new AdminItem(method.getMethodId(), method.getUserId(), status,
                summaries(List.of(detail), Map.of(method.getMethodId(), method)).get(method.getMethodId()));
    }

    // ---------- helpers ----------

    private Map<Long, Summary> withFullNumbers(Long ownerId, List<PaymentInstrument> rows, Map<Long, Summary> summaries) {
        Set<Long> own = rows.stream().filter(m -> ownerId.equals(m.getUserId())).map(PaymentInstrument::getMethodId)
                .collect(Collectors.toSet());
        if (own.isEmpty()) return summaries;
        Map<Long, Summary> out = new HashMap<>(summaries);
        for (BankAccountDetail d : details.findAllByMethodIdIn(own)) {
            Summary s = out.get(d.getMethodId());
            if (s == null || d.getAccountNumberCiphertext() == null) continue;
            String full;
            try { full = cipher.decrypt(ownerId, d.getAccountNumberCiphertext()); }
            catch (RuntimeException e) { continue; }
            out.put(d.getMethodId(), new Summary(s.bankId(), s.bankCode(), s.bankName(), s.branchId(), s.branchCode(),
                    s.branchName(), s.accountHolderName(), s.maskedAccountNumber(), s.currencyCode(), s.marketId(),
                    s.verificationStatus(), s.rejectionReason(), s.submittedAt(), s.reviewedAt(), s.proofUploaded(),
                    s.manualEntry(), s.swiftCode(), full));
        }
        return out;
    }

    private Map<Long, Summary> summaries(List<PaymentInstrument> rows) {
        Map<Long, PaymentInstrument> byId = rows.stream().collect(Collectors.toMap(PaymentInstrument::getMethodId, m -> m, (a, b) -> a));
        return summaries(details.findAllByMethodIdIn(byId.keySet()), byId);
    }

    private Map<Long, Summary> summaries(List<BankAccountDetail> list, Map<Long, PaymentInstrument> methods) {
        if (list.isEmpty()) return Map.of();
        Map<Long, Bank> bankById = byId(banks.findAllById(list.stream().map(BankAccountDetail::getBankId)
                        .filter(Objects::nonNull).distinct().toList()),
                Bank::getBankId);
        Map<Long, BankBranch> branchById = byId(branches.findAllById(list.stream().map(BankAccountDetail::getBranchId)
                .filter(Objects::nonNull).distinct().toList()), BankBranch::getBranchId);
        Map<Long, Summary> result = new HashMap<>();
        for (BankAccountDetail d : list) {
            Bank bank = d.getBankId() == null ? null : bankById.get(d.getBankId());
            boolean manualEntry = d.getBankId() == null;
            BankBranch branch = d.getBranchId() == null ? null : branchById.get(d.getBranchId());
            PaymentInstrument m = methods.get(d.getMethodId());
            String status = m == null ? null : m.getStatus();
            result.put(d.getMethodId(), new Summary(d.getBankId(), bank == null ? null : bank.getCode(),
                    manualEntry ? d.getManualBankName() : bank == null ? null : bank.getName(), d.getBranchId(),
                    branch == null ? null : branch.getCode(),
                    manualEntry ? d.getManualBranchName() : branch == null ? null : branch.getName(),
                    d.getAccountHolderName(), mask(d.getAccountNumberLast4()),
                    d.getCurrencyCode(), d.getMarketId(), status, REJECTED.equals(status) ? d.getRejectionReason() : null,
                    d.getSubmittedAt(), d.getReviewedAt(), d.getProofDocumentKey() != null, manualEntry,
                    manualEntry ? d.getManualSwiftCode() : branch != null && branch.getSwiftCode() != null ? branch.getSwiftCode()
                            : bank == null ? null : bank.getSwiftCode()));
        }
        return result;
    }

    private static <T> Map<Long, T> byId(Iterable<T> values, Function<T, Long> id) {
        Map<Long, T> map = new HashMap<>();
        values.forEach(v -> map.put(id.apply(v), v));
        return map;
    }

    private Map<Long, Long> activeBranchCounts(List<Long> bankIds) {
        Map<Long, Long> counts = new HashMap<>();
        if (bankIds.isEmpty()) return counts;
        for (Object[] row : branches.countActiveByBank(bankIds)) counts.put((Long) row[0], ((Number) row[1]).longValue());
        return counts;
    }

    /** Withdrawals are paid by bank transfer by finance (WithdrawalService), whichever card gateway is selected. */
    private boolean withdrawalsEnabled() {
        return true;
    }

    private record ProofFile(String key, String contentType) {}

    private static final Set<String> PROOF_TYPES = Set.of("application/pdf", "image/jpeg", "image/png", "image/webp");

    /**
     * The user's own private upload (customers/{id}/documents/ or providers/{id}/documents/), present in storage and
     * a PDF or image. Adds a field error otherwise.
     */
    private ProofFile proof(Long userId, String value, Map<String, String> errors) {
        String key = value == null ? "" : value.trim();
        if (key.startsWith("s3://")) key = key.substring(Math.max(key.indexOf('/', 5) + 1, 0));
        String message = "Upload a photo of your passbook's first page or a bank statement (PDF, JPG, PNG or WebP)";
        if (!key.matches("(?:customers|providers)/" + userId + "/documents/[A-Za-z0-9_-]+[.](?:pdf|jpg|png|webp)")) {
            errors.put("proofDocumentKey", message);
            return new ProofFile(null, null);
        }
        try {
            var file = key.startsWith("customers/") ? documents.inspectCustomerFile(userId, key)
                    : documents.inspectProviderFile(userId, key);
            String type = file.contentType() == null ? "" : file.contentType().toLowerCase(Locale.ROOT);
            if (!PROOF_TYPES.contains(type) || file.size() <= 0) {
                errors.put("proofDocumentKey", message);
                return new ProofFile(null, null);
            }
            return new ProofFile(key, type);
        } catch (IllegalArgumentException e) {
            errors.put("proofDocumentKey", "The uploaded file was not found. Upload it again");
            return new ProofFile(null, null);
        }
    }

    static String mask(String last4) {
        return last4 == null ? null : "•••• " + last4;
    }

    private static String label(String bankName, String last4) {
        String name = bankName.length() > 80 ? bankName.substring(0, 80) : bankName;
        return name + " " + mask(last4);
    }

    /** Audit payload without the account number. */
    private static Map<String, Object> safe(BankAccountDetail d, String bankKey) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("bankCode", bankKey);
        if (d.getManualBankName() != null) value.put("manualBankName", d.getManualBankName());
        value.put("branchId", d.getBranchId());
        value.put("accountNumberLast4", d.getAccountNumberLast4());
        value.put("marketId", d.getMarketId());
        return value;
    }

    private static String holderName(String raw, Map<String, String> errors) {
        String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        if (name.isEmpty()) errors.put("accountHolderName", "Enter the account holder name");
        else if (name.length() < HOLDER_MIN || name.length() > HOLDER_MAX)
            errors.put("accountHolderName", "Account holder name must be " + HOLDER_MIN + "-" + HOLDER_MAX + " characters");
        else if (!HOLDER.matcher(name).matches())
            errors.put("accountHolderName", "Use letters, spaces, full stops, apostrophes and hyphens only");
        return name;
    }

    private BankBranch branch(Bank bank, Long branchId, Map<String, String> errors) {
        if (branchId == null) {
            if (bank.isBranchRequired()) errors.put("branchId", "Select a branch");
            return null;
        }
        BankBranch branch = branches.findById(branchId)
                .filter(b -> bank.getBankId().equals(b.getBankId()) && "ACTIVE".equals(b.getStatus())).orElse(null);
        if (branch == null) errors.put("branchId", "Select a branch of the selected bank");
        return branch;
    }

    /** Never echoes the submitted value in a message. */
    private static String accountNumber(String raw, Bank bank, Map<String, String> errors) {
        String digits = raw == null ? "" : raw.replace(" ", "").replace("-", "");
        if (digits.isEmpty()) {
            errors.put("accountNumber", "Enter the account number");
        } else if (!DIGITS.matcher(digits).matches()) {
            errors.put("accountNumber", "Account number must contain digits only");
        } else if (bank != null && (digits.length() < bank.getAccountNumberMinLength()
                || digits.length() > bank.getAccountNumberMaxLength())) {
            errors.put("accountNumber", "Account number must be " + bank.getAccountNumberMinLength() + "-"
                    + bank.getAccountNumberMaxLength() + " digits for " + bank.getName());
        } else if (digits.length() < 4) {
            errors.put("accountNumber", "Account number is too short");
        }
        return digits;
    }

    /** Account of a typed (unlisted) bank: letters and digits after removing spaces and '-'. Never echoes it. */
    private static String manualAccountNumber(String raw, Map<String, String> errors) {
        String value = raw == null ? "" : raw.replace(" ", "").replace("-", "").toUpperCase(Locale.ROOT);
        if (value.isEmpty()) errors.put("accountNumber", "Enter the account number");
        else if (!MANUAL_ACCOUNT.matcher(value).matches())
            errors.put("accountNumber", "Account number must be 4-34 letters or digits");
        return value;
    }

    private static String clean(String raw) {
        String value = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        return value.isEmpty() ? null : value;
    }

    private Market market(Long marketId) {
        if (marketId == null) throw invalid(Map.of("marketId", "Select a market"));
        return markets.findById(marketId).filter(m -> "ACTIVE".equals(m.getStatus()))
                .orElseThrow(() -> new ResourceNotFoundException("Market not found", "MARKET_NOT_FOUND"));
    }

    private static String supportedCurrency(Market market) {
        try {
            return WalletService.currency(market.getDefaultCurrency());
        } catch (IllegalArgumentException e) {
            throw invalid(Map.of("marketId", "Bank accounts are not supported in this market yet"));
        }
    }

    private PaymentInstrument bankMethod(Long methodId) {
        return instruments.findById(methodId).filter(m -> PROVIDER.equals(m.getProvider()) && TYPE.equals(m.getType()))
                .orElseThrow(() -> new ResourceNotFoundException("Bank account not found", "BANK_ACCOUNT_NOT_FOUND"));
    }

    /** Locks the owner first (same order as the user's own delete and withdrawal calls), then re-reads the method. */
    private PaymentInstrument lockedBankMethod(Long methodId) {
        PaymentInstrument peek = bankMethod(methodId);
        users.lockById(peek.getUserId());
        return bankMethod(methodId);
    }

    private BankAccountDetail detailOf(Long methodId) {
        return details.findById(methodId)
                .orElseThrow(() -> new ResourceNotFoundException("Bank account not found", "BANK_ACCOUNT_NOT_FOUND"));
    }

    private void lockUser(Long id) {
        users.lockById(id).filter(u -> "ACTIVE".equals(u.getStatus())).orElseThrow(() -> new ConflictException("Inactive account"));
    }

    private static InvalidFieldsException invalid(Map<String, String> errors) {
        return new InvalidFieldsException("Check the highlighted bank account fields", INVALID, errors);
    }
}

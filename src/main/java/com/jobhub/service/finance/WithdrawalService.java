package com.jobhub.service.finance;

import com.jobhub.dto.customer.GatewayApi.Intent;
import com.jobhub.dto.customer.GatewayApi.Method;
import com.jobhub.dto.customer.WithdrawalsApi.*;
import static com.jobhub.dto.customer.WithdrawalsApi.PAID;
import static com.jobhub.dto.customer.WithdrawalsApi.PAYMASTER_GENERATED;
import static com.jobhub.dto.customer.WithdrawalsApi.PAYMENT_PROCESSING;
import static com.jobhub.dto.customer.WithdrawalsApi.PROCESSING;
import static com.jobhub.dto.customer.WithdrawalsApi.REJECTED;
import com.jobhub.entity.finance.GatewayIntent;
import com.jobhub.entity.finance.PaymentInstrument;
import com.jobhub.entity.finance.WalletWithdrawal;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.FundingModes;
import com.jobhub.payments.PaymentGateway;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.repository.finance.*;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.service.audit.AuditService;
import com.jobhub.service.engagement.NotificationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.DecimalFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;

/**
 * Withdrawals paid by manual bank transfer, for customers (refunds) and providers (earnings). Neither payment gateway
 * can send money to a bank account, so a finance admin transfers the money and records the outcome here.
 *
 * <p>Request: the amount (at least the minimum, at most the AVAILABLE balance) moves to RESERVED and the withdrawal is
 * PROCESSING. Paid: the reserved amount leaves the wallet to the payout account, with the bank reference. Rejected:
 * the reserved amount goes back to AVAILABLE. The user gets an inbox notification for both outcomes.
 */
@Service
@Transactional(readOnly = true)
public class WithdrawalService {
    public static final String PROVIDER = "MANUAL_PAYOUT";
    static final int REFERENCE_MAX = 100, REASON_MIN = 5, REASON_MAX = 500;

    private final GatewayIntentRepository intents;
    private final WalletWithdrawalRepository withdrawals;
    private final PaymentInstrumentRepository instruments;
    private final WalletRepository walletRows;
    private final WalletService wallets;
    private final BankAccountService bankAccounts;
    private final PaymentGateway gateway;
    private final UserRepository users;
    private final CustomerRepository customers;
    private final ServiceProviderRepository providers;
    private final NotificationService notifications;
    private final AuditService audit;
    private final BigDecimal minimum;

    public WithdrawalService(GatewayIntentRepository intents, WalletWithdrawalRepository withdrawals,
                             PaymentInstrumentRepository instruments, WalletRepository walletRows, WalletService wallets,
                             BankAccountService bankAccounts, PaymentGateway gateway, UserRepository users,
                             CustomerRepository customers, ServiceProviderRepository providers,
                             NotificationService notifications, AuditService audit,
                             @Value("${wallet.withdrawals.minimum:1000}") BigDecimal minimum) {
        this.intents = intents; this.withdrawals = withdrawals; this.instruments = instruments;
        this.walletRows = walletRows; this.wallets = wallets; this.bankAccounts = bankAccounts; this.gateway = gateway;
        this.users = users; this.customers = customers; this.providers = providers; this.notifications = notifications;
        this.audit = audit; this.minimum = minimum;
    }

    public BigDecimal minimum() { return minimum; }

    // ---------- customer / provider ----------

    /**
     * Holds the amount and creates a PROCESSING withdrawal. The same Idempotency-Key returns the same withdrawal;
     * reusing it for a different amount or account is a 409.
     */
    @Transactional
    public Intent request(Long userId, String currencyCode, BigDecimal requested, Long methodId, String key) {
        String currency = WalletService.currency(currencyCode);
        BigDecimal amount = WalletService.money(requested, currency);
        if (key == null || key.isBlank() || key.length() > 100)
            throw new IllegalArgumentException("Idempotency-Key is required, maximum 100 characters");
        if (amount.compareTo(minimum) < 0)
            throw new InvalidFieldsException("Amount is below the minimum withdrawal", "WITHDRAWAL_BELOW_MINIMUM",
                    Map.of("amount", "The minimum withdrawal is " + currency + " " + format(minimum)));
        users.lockById(userId).filter(u -> "ACTIVE".equals(u.getStatus()))
                .orElseThrow(() -> new ConflictException("Inactive account"));
        String requestKey = hash("CLIENT:" + key);
        String fingerprint = hash("WITHDRAWAL:" + currency + ":" + amount.toPlainString() + ":" + methodId);
        var previous = intents.findByUserIdAndProviderAndRequestKey(userId, PROVIDER, requestKey);
        if (previous.isPresent()) {
            if (!fingerprint.equals(previous.get().getRequestHash()))
                throw new ConflictException("Idempotency key was used for a different request");
            return response(previous.get());
        }
        // Provider penalties are recovered first; withdrawing is blocked while any remain unpaid.
        wallets.recoverProviderPenalties(userId, currency, userId);
        BigDecimal owed = wallets.outstandingPenalties(userId, currency);
        if (owed != null && owed.signum() > 0)
            throw new ConflictException("Pay the outstanding cancellation penalty of " + currency + " " + owed + " before withdrawing");
        requireBankAccount(userId, methodId, currency);

        var intent = new GatewayIntent();
        intent.setUserId(userId); intent.setProvider(PROVIDER); intent.setRequestKey(requestKey);
        intent.setRequestHash(fingerprint); intent.setPurpose("WITHDRAWAL"); intent.setCurrencyCode(currency);
        intent.setAmount(amount); intent.setMethodId(methodId); intent.setStatus("PENDING");
        intent = intents.save(intent);
        String mode = wallets.withdrawalPosting(userId, currency, amount, intent.getIntentId(), "WITHDRAW_RESERVE",
                null, userId, null);

        var row = new WalletWithdrawal();
        row.setIntentId(intent.getIntentId()); row.setUserId(userId); row.setAccountType(accountType(userId));
        row.setFundingMode(mode); row.setStatus(PROCESSING);
        withdrawals.save(row);
        audit.record(userId, "WITHDRAWAL_REQUESTED", "WITHDRAWAL", intent.getIntentId(), null,
                Map.of("amount", amount, "currency", currency, "methodId", methodId, "fundingMode", mode));
        return response(intent);
    }

    public Page<View> mine(Long userId, int page, int size) {
        checkPage(page, size);
        var rows = withdrawals.findAllByUserIdOrderByIntentIdDesc(userId, PageRequest.of(page, size));
        var intentsById = intentsOf(rows.getContent());
        var methods = methods(intentsById.values());
        return rows.map(w -> view(w, intentsById.get(w.getIntentId()), methods));
    }

    public View mine(Long userId, Long withdrawalId) {
        var w = withdrawals.findById(withdrawalId).filter(x -> userId.equals(x.getUserId()))
                .orElseThrow(() -> new ResourceNotFoundException("Withdrawal not found"));
        var intent = intentOf(w);
        return view(w, intent, methods(List.of(intent)));
    }

    // ---------- finance admin ----------

    /** PROCESSING, PAYMASTER_GENERATED and PAYMENT_PROCESSING oldest first (the payout queue); PAID and REJECTED newest first. */
    public Page<AdminItem> queue(String status, int page, int size) {
        String wanted = status == null || status.isBlank() ? PROCESSING : status.trim().toUpperCase(Locale.ROOT);
        if (!Set.of(PROCESSING, PAYMASTER_GENERATED, PAYMENT_PROCESSING, PAID, REJECTED).contains(wanted))
            throw new IllegalArgumentException("status must be PROCESSING, PAYMASTER_GENERATED, PAYMENT_PROCESSING, PAID or REJECTED");
        checkPage(page, size);
        var rows = !PAID.equals(wanted) && !REJECTED.equals(wanted)
                ? withdrawals.findAllByStatusOrderByIntentIdAsc(wanted, PageRequest.of(page, size))
                : withdrawals.findAllByStatusOrderByIntentIdDesc(wanted, PageRequest.of(page, size));
        var intentsById = intentsOf(rows.getContent());
        var methods = methods(intentsById.values());
        return rows.map(w -> adminItem(w, intentsById.get(w.getIntentId()), methods));
    }

    /** Includes the full account number for the transfer; the read is audited by the bank account service. */
    @Transactional
    public AdminDetail detail(Long adminId, Long withdrawalId) {
        var w = withdrawals.findById(withdrawalId).orElseThrow(() -> new ResourceNotFoundException("Withdrawal not found"));
        var intent = intentOf(w);
        var method = instruments.findById(intent.getMethodId()).orElse(null);
        String accountNumber = method != null && BankAccountService.PROVIDER.equals(method.getProvider())
                ? bankAccounts.detail(adminId, method.getMethodId()).accountNumber() : null;
        var wallet = walletRows.findByUserIdAndCurrencyCode(w.getUserId(), intent.getCurrencyCode()).orElse(null);
        audit.record(adminId, "WITHDRAWAL_VIEWED", "WITHDRAWAL", withdrawalId, null, Map.of("ownerUserId", w.getUserId()));
        return new AdminDetail(adminItem(w, intent, methods(List.of(intent))), accountNumber,
                wallet == null ? null : wallet.getAvailableBalance(), wallet == null ? null : wallet.getReservedBalance(),
                wallet == null ? null : wallet.getStatus());
    }

    /**
     * The money was sent. Repeating it with the same reference returns the same result. Allowed from PROCESSING (paid
     * by hand) or PAYMENT_PROCESSING (its Paymaster file was sent to the bank), not while PAYMASTER_GENERATED.
     */
    @Transactional
    public AdminItem markPaid(Long adminId, Long withdrawalId, MarkPaid input) {
        String reference = input == null || input.bankReference() == null ? "" : input.bankReference().trim();
        if (reference.isEmpty() || reference.length() > REFERENCE_MAX || !reference.matches("[\\p{L}\\p{N} ._/#:-]+"))
            throw new InvalidFieldsException("Invalid bank reference", "INVALID_BANK_REFERENCE",
                    Map.of("bankReference", "Enter the bank transfer reference (1-" + REFERENCE_MAX
                            + " letters, digits, spaces or . _ / # : -)"));
        var w = lockForReview(withdrawalId);
        var intent = intentOf(w);
        if (PAID.equals(w.getStatus()) && reference.equals(w.getBankReference()))
            return adminItem(w, intent, methods(List.of(intent)));
        String before = w.getStatus();
        if (PAYMASTER_GENERATED.equals(before))
            throw new ConflictException("Download the Paymaster file and mark it payment processing first",
                    "PAYMASTER_FILE_NOT_PROCESSING");
        if (!PAYMENT_PROCESSING.equals(before)) requireProcessing(w);
        wallets.withdrawalPosting(w.getUserId(), intent.getCurrencyCode(), intent.getAmount(), intent.getIntentId(),
                "WITHDRAW_SUCCESS", w.getFundingMode(), adminId, reference);
        close(adminId, w, intent, PAID, "SUCCEEDED");
        w.setBankReference(reference);
        withdrawals.save(w);
        audit.record(adminId, "WITHDRAWAL_PAID", "WITHDRAWAL", withdrawalId, Map.of("status", before),
                Map.of("status", PAID, "bankReference", reference, "amount", intent.getAmount()));
        notifications.recordAccountNotice(w.getUserId(), w.getAccountType(), "WITHDRAWAL_PAID", "Withdrawal sent",
                "We sent " + intent.getCurrencyCode() + " " + format(intent.getAmount())
                        + " to your bank account. Reference: " + reference + ". It can take 1-2 working days to appear.",
                "WITHDRAWAL", withdrawalId);
        return adminItem(w, intent, methods(List.of(intent)));
    }

    /** Not sent: the held amount goes back to the user's available balance. */
    @Transactional
    public AdminItem reject(Long adminId, Long withdrawalId, Reject input) {
        String reason = input == null || input.reason() == null ? "" : input.reason().trim();
        if (reason.length() < REASON_MIN || reason.length() > REASON_MAX)
            throw new InvalidFieldsException("Invalid reason", "INVALID_REASON",
                    Map.of("reason", "Reason must be " + REASON_MIN + "-" + REASON_MAX + " characters"));
        var w = lockForReview(withdrawalId);
        var intent = intentOf(w);
        requireProcessing(w);
        wallets.withdrawalPosting(w.getUserId(), intent.getCurrencyCode(), intent.getAmount(), intent.getIntentId(),
                "WITHDRAW_RELEASE", w.getFundingMode(), adminId, null);
        close(adminId, w, intent, REJECTED, "FAILED");
        w.setRejectionReason(reason);
        withdrawals.save(w);
        audit.record(adminId, "WITHDRAWAL_REJECTED", "WITHDRAWAL", withdrawalId, Map.of("status", PROCESSING),
                Map.of("status", REJECTED, "reason", reason, "amount", intent.getAmount()));
        notifications.recordAccountNotice(w.getUserId(), w.getAccountType(), "WITHDRAWAL_REJECTED", "Withdrawal not sent",
                "Your withdrawal of " + intent.getCurrencyCode() + " " + format(intent.getAmount())
                        + " was not sent: " + reason + ". The money is back in your wallet.",
                "WITHDRAWAL", withdrawalId);
        return adminItem(w, intent, methods(List.of(intent)));
    }

    // ---------- helpers ----------

    /** Locks the owner first (same order as a new request: user, then wallet rows), then the withdrawal row. */
    private WalletWithdrawal lockForReview(Long withdrawalId) {
        var peek = withdrawals.findById(withdrawalId).orElseThrow(() -> new ResourceNotFoundException("Withdrawal not found"));
        users.lockById(peek.getUserId());
        return withdrawals.lockById(withdrawalId).orElseThrow(() -> new ResourceNotFoundException("Withdrawal not found"));
    }

    private static void requireProcessing(WalletWithdrawal w) {
        if (!PROCESSING.equals(w.getStatus()))
            throw new ConflictException("This withdrawal is already " + w.getStatus().toLowerCase(Locale.ROOT),
                    "WITHDRAWAL_ALREADY_PROCESSED");
    }

    private void close(Long adminId, WalletWithdrawal w, GatewayIntent intent, String status, String intentStatus) {
        w.setStatus(status); w.setProcessedByUserId(adminId); w.setProcessedAt(Instant.now());
        intent.setStatus(intentStatus);
        intents.save(intent);
    }

    /** A verified real bank account in this currency; a mock test account only while the mock gateway is on. */
    private void requireBankAccount(Long userId, Long methodId, String currency) {
        if (methodId == null) throw new IllegalArgumentException("Select a verified bank account");
        var m = instruments.findById(methodId)
                .filter(x -> userId.equals(x.getUserId()) && BankAccountService.TYPE.equals(x.getType()))
                .orElseThrow(() -> new ResourceNotFoundException("Verified payment method not found", "PAYMENT_METHOD_NOT_FOUND"));
        if (BankAccountService.PROVIDER.equals(m.getProvider())) { bankAccounts.requireWithdrawable(m, currency); return; }
        if (!(gateway.isMock() && gateway.name().equals(m.getProvider()) && "VERIFIED_MOCK".equals(m.getStatus())))
            throw new ResourceNotFoundException("Verified payment method not found", "PAYMENT_METHOD_NOT_FOUND");
    }

    private String accountType(Long userId) {
        return providers.findByUserId(userId).isPresent() ? NotificationService.PROVIDER : NotificationService.CUSTOMER;
    }

    private GatewayIntent intentOf(WalletWithdrawal w) {
        return intents.findById(w.getIntentId()).orElseThrow(() -> new IllegalStateException("Withdrawal intent missing"));
    }

    private Map<Long, GatewayIntent> intentsOf(List<WalletWithdrawal> rows) {
        Map<Long, GatewayIntent> result = new HashMap<>();
        intents.findAllById(rows.stream().map(WalletWithdrawal::getIntentId).toList()).forEach(i -> result.put(i.getIntentId(), i));
        return result;
    }

    private Map<Long, Method> methods(Collection<GatewayIntent> rows) {
        var ids = rows.stream().map(GatewayIntent::getMethodId).filter(Objects::nonNull).distinct().toList();
        Map<Long, Method> result = new HashMap<>();
        if (ids.isEmpty()) return result;
        List<PaymentInstrument> found = instruments.findAllByMethodIdIn(ids);
        bankAccounts.methods(found.stream().filter(m -> BankAccountService.PROVIDER.equals(m.getProvider())).toList())
                .forEach(m -> result.put(m.methodId(), m));
        found.stream().filter(m -> !result.containsKey(m.getMethodId())).forEach(m -> result.put(m.getMethodId(),
                new Method(m.getMethodId(), m.getType(), m.getDisplayLabel(), m.getBrand(), m.getStatus())));
        return result;
    }

    /** Paymaster states are internal: the owner sees PROCESSING until the withdrawal is paid or rejected. */
    static String ownerStatus(String status) {
        return PAYMASTER_GENERATED.equals(status) || PAYMENT_PROCESSING.equals(status) ? PROCESSING : status;
    }

    private View view(WalletWithdrawal w, GatewayIntent i, Map<Long, Method> methods) {
        Method m = i == null ? null : methods.get(i.getMethodId());
        return new View(w.getIntentId(), ownerStatus(w.getStatus()), i == null ? null : money(i.getAmount()),
                i == null ? null : i.getCurrencyCode(), i == null ? null : i.getMethodId(),
                m == null ? null : m.displayLabel(), m == null ? null : m.bankAccount(), w.getBankReference(),
                w.getRejectionReason(), requestedAt(w), w.getProcessedAt());
    }

    private AdminItem adminItem(WalletWithdrawal w, GatewayIntent i, Map<Long, Method> methods) {
        Method m = i == null ? null : methods.get(i.getMethodId());
        var user = users.findById(w.getUserId()).orElse(null);
        return new AdminItem(w.getIntentId(), w.getUserId(), w.getAccountType(), name(w), user == null ? null : user.getPhoneNumber(),
                user == null ? null : user.getEmail(), w.getStatus(), i == null ? null : money(i.getAmount()),
                i == null ? null : i.getCurrencyCode(), w.getFundingMode(), !FundingModes.liveCard(w.getFundingMode()),
                i == null ? null : i.getMethodId(), m == null ? null : m.displayLabel(), m == null ? null : m.bankAccount(),
                w.getBankReference(), w.getRejectionReason(), w.getProcessedByUserId(), requestedAt(w), w.getProcessedAt(),
                w.getPaymasterFileId());
    }

    private String name(WalletWithdrawal w) {
        String first = null, last = null;
        if (NotificationService.PROVIDER.equals(w.getAccountType())) {
            var p = providers.findByUserId(w.getUserId()).orElse(null);
            if (p != null) { first = p.getFirstName(); last = p.getLastName(); }
        } else {
            var c = customers.findByUserId(w.getUserId()).orElse(null);
            if (c != null) { first = c.getFirstName(); last = c.getLastName(); }
        }
        String name = ((first == null ? "" : first) + " " + (last == null ? "" : last)).trim();
        return name.isEmpty() ? null : name;
    }

    private static Instant requestedAt(WalletWithdrawal w) {
        return w.getCreatedAt() == null ? null : w.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant();
    }

    private static BigDecimal money(BigDecimal value) {
        return value == null ? null : value.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private static String format(BigDecimal value) {
        return new DecimalFormat("#,##0.00").format(value);
    }

    private static void checkPage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("page >= 0 and size 1-100 are required");
    }

    private static Intent response(GatewayIntent i) {
        return new Intent(i.getIntentId(), i.getPurpose(), i.getCurrencyCode(), i.getAmount(), i.getJobId(), i.getMethodId(), i.getStatus());
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}

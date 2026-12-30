package com.jobhub.service.finance;

import com.jobhub.dto.customer.WalletApi.*;
import com.jobhub.entity.finance.*;
import com.jobhub.entity.job.Job;
import com.jobhub.exception.*;
import com.jobhub.payments.FundingModes;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.repository.finance.*;
import com.jobhub.repository.job.*;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.service.audit.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.*;
import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class WalletService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.jobhub.payments.PaymentGateway selectedGateway;
    private String paymentProvider="DISABLED";
    private static final BigDecimal LIMIT = new BigDecimal("99999999999999.9999");
    private final WalletRepository wallets;
    private final WalletOperationRepository operations;
    private final WalletLedgerRepository ledger;
    private final UserRepository users;
    private final JobRepository jobs;
    private final CustomerRepository customers;
    private final JobProviderAssignmentRepository jobProviders;
    private final ServiceProviderRepository providers;
    private final MarketRepository markets;
    private final AuditService audit;
    private final BookingRequestRepository bookingRequests;
    private final BookingPaymentNoticeRepository paymentNotices;

    public List<Balance> list(Long userId) {
        return wallets.findAllByUserIdOrderByCurrencyCodeAsc(userId).stream()
                .filter(w -> "LKR".equals(w.getCurrencyCode())).map(this::balance).toList();
    }
    public Balance get(Long userId, String currency) { return balance(owned(userId, currency(currency))); }

    /** Read-only pre-check before a WALLET booking request is sent to providers. Nothing is reserved;
     *  confirm-wallet locks the wallet and checks again against the accepted price. */
    @Transactional(readOnly = true)
    public void requireAvailable(Long userId, String currencyCode, BigDecimal amount) {
        String currency = currency(currencyCode);
        BigDecimal required = money(amount, currency);
        BigDecimal available = wallets.findByUserIdAndCurrencyCode(userId, currency)
                .map(w -> bucket(w, "AVAILABLE")).orElse(BigDecimal.ZERO);
        if (available.compareTo(required) < 0) throw new InsufficientWalletFundsException(currency, required, available);
    }

    @Transactional
    public Balance open(Long userId, String currency) {
        String selectedCurrency = currency(currency);
        if (markets.findAllByStatusOrderByNameAsc("ACTIVE").stream().noneMatch(m -> currencyEquals(m.getDefaultCurrency(), selectedCurrency))) {
            throw new IllegalArgumentException("Currency is not enabled in an active market");
        }
        lockUsers(List.of(userId));
        return balance(lockedWallet(userId, selectedCurrency));
    }
    public Page<Entry> history(Long userId, String currency, Pageable pageable) {
        var wallet = owned(userId, currency(currency));
        var page=ledger.findAllByWalletIdOrderByWalletLedgerEntryIdDesc(wallet.getWalletId(),pageable);
        var metadata=new HashMap<Long,WalletOperation>();
        operations.findAllById(page.getContent().stream().map(WalletLedgerEntry::getOperationId).distinct().toList())
                .forEach(op -> metadata.put(op.getOperationId(),op));
        return page.map(e -> {
            var op=metadata.get(e.getOperationId());
            return new Entry(e.getWalletLedgerEntryId(),e.getOperationId(),e.getCurrencyCode(),e.getBucket(),e.getDelta(),
                    e.getBalanceBefore(),e.getBalanceAfter(),e.getCreatedAt(),op==null?null:op.getType(),op==null?null:op.getJobId(),
                    op==null?null:op.getAmount(),op==null?null:op.getPlatformFeePercentage(),op==null?null:op.getPlatformFee(),
                    op==null?null:op.getProviderEarnings(),op==null?null:op.getFundingMode(),op==null?null:op.getPaymentReference());
        });
    }
    @Transactional
    public Reconciliation reconcile(Long userId, String currency) {
        lockUsers(List.of(userId));
        var wallet = wallets.lockOwned(userId, currency(currency)).orElseThrow(() -> new ResourceNotFoundException("Wallet not found"));
        var totals = totals(wallet);
        boolean balanced = matches(wallet.getAvailableBalance(), totals.get("AVAILABLE"))
                && matches(wallet.getReservedBalance(), totals.get("RESERVED")) && matches(wallet.getPendingBalance(), totals.get("PENDING"));
        return new Reconciliation(wallet.getWalletId(), balanced, totals.get("AVAILABLE"), totals.get("RESERVED"), totals.get("PENDING"));
    }

    @Transactional
    public Operation reserveBooking(Long userId, Long jobId) {
        requireLegacyBooking(jobId);
        return reserve(userId,jobId,false);
    }
    /** Internal request confirmation hook; its caller owns the surrounding atomic confirmation.
     *  Insufficient funds is thrown before any posting, so it must not poison the caller's transaction
     *  (the caller records the failed attempt and opens the retry window). */
    @Transactional(noRollbackFor=com.jobhub.exception.InsufficientWalletFundsException.class)
    public Operation reserveRequestBooking(Long userId,Long jobId) {
        var r=bookingRequests.lockByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking request not found"));
        if(!userId.equals(r.getUserId()))throw new ResourceNotFoundException("Booking not found");
        if(!"AWAITING_CUSTOMER_CONFIRMATION".equals(r.getStatus()) || r.getConfirmationExpiresAt()==null
                || !java.time.Instant.now().isBefore(r.getConfirmationExpiresAt()))
            throw new ConflictException("Wallet reservation requires timely customer confirmation after provider acceptance");
        return reserve(userId,jobId,true);
    }
    private Operation reserve(Long userId,Long jobId,boolean requestFlow) {
        var job = job(jobId);
        var customer = customers.findByUserId(userId).orElseThrow(() -> new ResourceNotFoundException("Customer profile not found"));
        if (!customer.getCustomerId().equals(job.getCustomerId())) throw new ResourceNotFoundException("Booking not found");
        if (!"WALLET".equals(job.getPaymentMethod())) throw new IllegalArgumentException("This booking does not use WALLET");
        String key = "BOOKING:" + jobId + ":RESERVE";
        var previous = operations.findLockedByOperationKey(key);
        if (previous.isPresent()) {
            var op=previous.get();
            if(requestFlow && (!"BOOKING_RESERVE".equals(op.getType()) || !"POSTED".equals(op.getStatus())
                    || !userId.equals(op.getOwnerUserId()) || !"RESERVED".equals(job.getPaymentStatus())
                    || !Objects.equals(op.getCurrencyCode(),job.getCurrencyCode())
                    || money(job.getExpectedAmount(),job.getCurrencyCode()).compareTo(op.getAmount())!=0))
                throw new ConflictException("Existing wallet reservation does not match the booking");
            return response(op);
        }
        if (!(requestFlow ? Set.of("AWAITING_PAYMENT") : Set.of("PENDING", "ACCEPTED", "CONFIRMED")).contains(job.getJobStatus()) || !"PENDING".equals(job.getPaymentStatus())) {
            throw new ConflictException("Booking cannot be reserved in its current state");
        }
        String currency = currency(job.getCurrencyCode());
        BigDecimal amount = money(job.getExpectedAmount(), currency);
        lockUsers(List.of(userId));
        var wallet = lockedWallet(userId, currency);
        if(FundingModes.sandboxCard(wallet.getFundingMode()))throw new ConflictException("Sandbox earnings cannot fund wallet bookings");
        if(requestFlow && bucket(wallet,"AVAILABLE").compareTo(amount)<0)
            throw new InsufficientWalletFundsException(currency,amount,bucket(wallet,"AVAILABLE"));
        if(requestFlow && !FundingModes.in(FundingModes.SPENDABLE,wallet.getFundingMode()))
            throw new ConflictException("Wallet funding source requires reconciliation before booking");
        var operation = operation(key, "BOOKING_RESERVE", userId, job, amount, userId, "POSTED");
        if(FundingModes.liveCard(wallet.getFundingMode()) || requestFlow)operation.setFundingMode(wallet.getFundingMode());
        post(operation, List.of(new Posting(wallet, "AVAILABLE", amount.negate()), new Posting(wallet, "RESERVED", amount)));
        job.setPaymentStatus("RESERVED"); jobs.save(job);
        return response(operation);
    }

    /** Internal SPI integration entry point; never accepts raw HTTP payment claims. */
    @Transactional
    public void gatewayMovement(Long userId, String currency, BigDecimal amount, Long intentId, String effect) {
        if (!"MOCK".equalsIgnoreCase(selectedGateway == null ? paymentProvider : selectedGateway.name())) throw new PaymentUnavailableException("Mock ledger effects are disabled");
        currency = currency(currency); amount = money(amount,currency);
        lockUsers(List.of(userId));
        String key="GATEWAY:"+intentId+":"+effect;
        if (operations.findByOperationKey(key).isPresent()) return;
        var wallet=lockedWallet(userId,currency);
        if (!"MOCK".equals(wallet.getFundingMode()) && (bucket(wallet,"AVAILABLE").signum()!=0
                || bucket(wallet,"RESERVED").signum()!=0 || bucket(wallet,"PENDING").signum()!=0)) {
            throw new ConflictException("Mock and existing non-mock funds cannot be mixed");
        }
        wallet.setFundingMode("MOCK");
        var op=new WalletOperation();op.setOperationKey(key);op.setType(effect);op.setOwnerUserId(userId);
        op.setFundingMode("MOCK");
        op.setCurrencyCode(currency);op.setAmount(amount);op.setActorUserId(userId);op.setStatus("POSTED");op=operations.save(op);
        List<Posting> postings=switch(effect) {
            case "TOPUP" -> List.of(new Posting(null,"EXTERNAL_CLEARING",amount.negate()),new Posting(wallet,"AVAILABLE",amount));
            case "TOPUP_REFUND" -> List.of(new Posting(wallet,"AVAILABLE",amount.negate()),new Posting(null,"EXTERNAL_CLEARING",amount));
            case "WITHDRAW_RESERVE" -> List.of(new Posting(wallet,"AVAILABLE",amount.negate()),new Posting(wallet,"RESERVED",amount));
            case "WITHDRAW_SUCCESS" -> List.of(new Posting(wallet,"RESERVED",amount.negate()),new Posting(null,"EXTERNAL_CLEARING",amount));
            case "WITHDRAW_RELEASE" -> List.of(new Posting(wallet,"RESERVED",amount.negate()),new Posting(wallet,"AVAILABLE",amount));
            default -> throw new IllegalArgumentException("Unknown gateway ledger effect");
        };
        post(op,postings);
    }

    /**
     * Ledger effect of a withdrawal paid by bank transfer (see WithdrawalService), for real or mock wallet money.
     * WITHDRAW_RESERVE moves the amount from AVAILABLE to RESERVED and returns the wallet's funding mode;
     * WITHDRAW_SUCCESS (money sent) moves it from RESERVED to the payout account of {@code fundingMode};
     * WITHDRAW_RELEASE (rejected) moves it back to AVAILABLE. Keys are GATEWAY:{intentId}:{effect}, so wallet
     * activity shows them on the withdrawal's intent row; repeating an effect does nothing.
     */
    @Transactional
    public String withdrawalPosting(Long userId, String currency, BigDecimal amount, Long intentId, String effect,
                                    String fundingMode, Long actorId, String reference) {
        currency(currency); amount = money(amount, currency);
        String key = "GATEWAY:" + intentId + ":" + effect;
        var previous = operations.findByOperationKey(key);
        if (previous.isPresent()) return previous.get().getFundingMode();
        lockUsers(List.of(userId));
        var wallet = lockedWallet(userId, currency);
        String mode = "WITHDRAW_RESERVE".equals(effect) ? wallet.getFundingMode() : fundingMode;
        if ("WITHDRAW_RESERVE".equals(effect) && bucket(wallet, "AVAILABLE").compareTo(amount) < 0)
            throw new InsufficientWalletFundsException(currency, amount, bucket(wallet, "AVAILABLE"));
        if (!FundingModes.in(FundingModes.CARD_OR_MOCK, mode))
            throw new ConflictException("This wallet balance cannot be withdrawn yet; contact support", "WALLET_NOT_WITHDRAWABLE");
        List<Posting> postings = switch (effect) {
            case "WITHDRAW_RESERVE" -> List.of(new Posting(wallet, "AVAILABLE", amount.negate()), new Posting(wallet, "RESERVED", amount));
            case "WITHDRAW_SUCCESS" -> List.of(new Posting(wallet, "RESERVED", amount.negate()),
                    new Posting(null, FundingModes.payoutAccount(mode), amount));
            case "WITHDRAW_RELEASE" -> List.of(new Posting(wallet, "RESERVED", amount.negate()), new Posting(wallet, "AVAILABLE", amount));
            default -> throw new IllegalArgumentException("Unknown withdrawal ledger effect");
        };
        var op = new WalletOperation(); op.setOperationKey(key); op.setType(effect); op.setOwnerUserId(userId);
        op.setCurrencyCode(currency); op.setAmount(amount); op.setActorUserId(actorId); op.setStatus("PENDING");
        op.setFundingMode(mode); op.setPaymentReference(reference);
        op = operations.save(op);
        post(op, postings);
        return mode;
    }

    /**
     * A wallet top-up paid by card (Genie), after the payment was read back from the gateway: the gateway's clearing
     * account pays the wallet's AVAILABLE bucket. Key GATEWAY:{intentId}:TOPUP, so it shows on the intent's activity
     * row; repeating it does nothing. Fails (and posts nothing) when the wallet is frozen or holds money of another
     * environment, for example sandbox money in a live top-up.
     */
    @Transactional
    public void cardTopup(Long userId, String currency, BigDecimal amount, Long intentId, String fundingMode, String reference) {
        currency = currency(currency); amount = money(amount, currency);
        if (!FundingModes.card(fundingMode)) throw new IllegalArgumentException("Not a card funding mode: " + fundingMode);
        String key = "GATEWAY:" + intentId + ":TOPUP";
        if (operations.findByOperationKey(key).isPresent()) return;
        lockUsers(List.of(userId));
        var wallet = lockedWallet(userId, currency);
        var op = new WalletOperation(); op.setOperationKey(key); op.setType("TOPUP"); op.setOwnerUserId(userId);
        op.setCurrencyCode(currency); op.setAmount(amount); op.setActorUserId(userId); op.setStatus("PENDING");
        op.setFundingMode(fundingMode); op.setPaymentReference(reference);
        op = operations.save(op);
        post(op, List.of(new Posting(null, FundingModes.clearingAccount(fundingMode), amount.negate()),
                new Posting(wallet, "AVAILABLE", amount)));
    }

    /**
     * Genie reversed (voided) a top-up that was already credited. Takes the amount back from AVAILABLE when it is
     * still there and returns true; otherwise freezes the wallet for finance review and returns false.
     */
    @Transactional
    public boolean reverseCardTopup(Long userId, String currency, BigDecimal amount, Long intentId, String fundingMode, String reference) {
        currency = currency(currency); amount = money(amount, currency);
        String key = "GATEWAY:" + intentId + ":TOPUP_REFUND";
        if (operations.findByOperationKey(key).isPresent()) return true;
        if (operations.findByOperationKey("GATEWAY:" + intentId + ":TOPUP").isEmpty()) return true;
        lockUsers(List.of(userId));
        var wallet = lockedWallet(userId, currency);
        if (!"ACTIVE".equals(wallet.getStatus()) || bucket(wallet, "AVAILABLE").compareTo(amount) < 0) {
            if (!"FROZEN".equals(wallet.getStatus())) {
                String old = wallet.getStatus(); wallet.setStatus("FROZEN"); wallets.save(wallet);
                audit.record(null, "CARD_TOPUP_REVERSAL_REVIEW", "WALLET", wallet.getWalletId(),
                        Map.of("status", old), Map.of("status", "FROZEN", "intentId", intentId));
            }
            return false;
        }
        var op = new WalletOperation(); op.setOperationKey(key); op.setType("TOPUP_REFUND"); op.setOwnerUserId(userId);
        op.setCurrencyCode(currency); op.setAmount(amount); op.setActorUserId(null); op.setStatus("PENDING");
        op.setFundingMode(fundingMode); op.setPaymentReference(reference);
        op = operations.save(op);
        post(op, List.of(new Posting(wallet, "AVAILABLE", amount.negate()),
                new Posting(null, FundingModes.clearingAccount(fundingMode), amount)));
        return true;
    }

    /**
     * A card payment that succeeded for a booking that was already cancelled, expired or otherwise stopped: the full
     * amount goes from the gateway's clearing account to the customer's AVAILABLE balance. Key
     * BOOKING:{jobId}:LATE_PAYMENT:{paymentId}, so repeating a notice does nothing. Never throws for a wallet that
     * cannot take the money now (inactive user, frozen wallet, money of another environment): it posts nothing and
     * returns false, leaving the payment for finance review. Called inside the payment-notice transaction, where an
     * exception would undo the record of the payment itself.
     */
    @Transactional
    public boolean refundLateCardPayment(Long customerUserId, Long jobId, BigDecimal amount, String fundingMode, String paymentId) {
        if (!FundingModes.card(fundingMode) || paymentId == null) return false;
        var job = jobs.findById(jobId).orElse(null);
        if (job == null) return false;
        String currency = currency(job.getCurrencyCode()); amount = money(amount, currency);
        String key = "BOOKING:" + jobId + ":LATE_PAYMENT:" + paymentId;
        if (operations.findByOperationKey(key).isPresent()) return true;
        if (users.findById(customerUserId).filter(u -> "ACTIVE".equals(u.getStatus())).isEmpty()) return false;
        lockUsers(List.of(customerUserId));
        var wallet = lockedWallet(customerUserId, currency);
        if (!"ACTIVE".equals(wallet.getStatus())
                || !FundingModes.sameEnvironment(fundingMode, wallet.getFundingMode()) && hasFunds(wallet)) return false;
        var op = operation(key, "CARD_LATE_PAYMENT_REFUND", customerUserId, job, amount, null, "PROCESSING");
        op.setFundingMode(fundingMode); op.setPaymentReference(paymentId);
        post(op, List.of(new Posting(null, FundingModes.clearingAccount(fundingMode), amount.negate()),
                new Posting(wallet, "AVAILABLE", amount)));
        audit.record(null, "CARD_LATE_PAYMENT_REFUNDED", "WALLET_OPERATION", op.getOperationId(), null, response(op));
        return true;
    }

    @Transactional
    public Operation releaseCancelledBooking(Long actorId, Long jobId) {
        requireLegacyBooking(jobId);
        var job = job(jobId);
        if (!Set.of("CANCELLED", "REJECTED", "EXPIRED").contains(job.getJobStatus())) {
            throw new ConflictException("Only cancelled, rejected or expired bookings can release reserved funds");
        }
        var reservation = reservation(jobId);
        requireReservationCurrency(job, reservation);
        String key = "BOOKING:" + jobId + ":RELEASE";
        var previous = operations.findByOperationKey(key);
        if (previous.isPresent()) return response(previous.get());
        if (!"RESERVED".equals(job.getPaymentStatus()) || operations.findByOperationKey("BOOKING:" + jobId + ":SETTLE")
                .filter(o -> "POSTED".equals(o.getStatus())).isPresent()) throw new ConflictException("Funds are not releasable");
        lockUsers(List.of(reservation.getOwnerUserId()));
        var wallet = lockedWallet(reservation.getOwnerUserId(), reservation.getCurrencyCode());
        var operation = operation(key, "BOOKING_RELEASE", reservation.getOwnerUserId(), job, reservation.getAmount(), actorId, "POSTED");
        post(operation, List.of(new Posting(wallet, "RESERVED", reservation.getAmount().negate()),
                new Posting(wallet, "AVAILABLE", reservation.getAmount())));
        job.setPaymentStatus("RELEASED"); jobs.save(job);
        return response(operation);
    }

    @Transactional
    public Operation requestSettlement(Long actorId, Long jobId) {
        requireLegacyBooking(jobId);
        var job = job(jobId);
        String key = "BOOKING:" + jobId + ":SETTLE";
        var previous = operations.findByOperationKey(key);
        if (previous.isPresent()) return response(previous.get());
        if (!"COMPLETED".equals(job.getJobStatus()) || !"RESERVED".equals(job.getPaymentStatus())) {
            throw new ConflictException("Settlement requires a completed wallet-reserved booking");
        }
        var reserved = reservation(jobId);
        requireReservationCurrency(job, reserved);
        var op = operation(key, "BOOKING_SETTLE", reserved.getOwnerUserId(), job, reserved.getAmount(), actorId, "PENDING_APPROVAL");
        audit.record(actorId, "WALLET_SETTLEMENT_REQUESTED", "WALLET_OPERATION", op.getOperationId(), null, response(op));
        return response(op);
    }

    @Transactional
    public Operation approveSettlement(Long actorId, Long jobId) {
        requireLegacyBooking(jobId);
        var job = job(jobId);
        var op = operations.findByOperationKey("BOOKING:" + jobId + ":SETTLE")
                .orElseThrow(() -> new ResourceNotFoundException("Settlement request not found"));
        requireReservationCurrency(job, reservation(jobId));
        if (!op.getCurrencyCode().equals(job.getCurrencyCode())) throw new ConflictException("Settlement currency changed");
        if (actorId.equals(op.getActorUserId())) throw new ConflictException("A different finance administrator must approve settlement");
        if ("POSTED".equals(op.getStatus())) return response(op);
        if (!"PENDING_APPROVAL".equals(op.getStatus()) || !"COMPLETED".equals(job.getJobStatus()) || !"RESERVED".equals(job.getPaymentStatus())) {
            throw new ConflictException("Settlement state changed");
        }
        if (money(job.getTotalAmount(), op.getCurrencyCode()).compareTo(op.getAmount()) != 0) {
            throw new ConflictException("Booking amount changed; reconciliation is required");
        }
        List<Long> providerIds = jobProviders.findAllByJobIdOrderByJobProviderAssignmentIdAsc(jobId).stream()
                .filter(p -> "ASSIGNED".equals(p.getStatus()) || "COMPLETED".equals(p.getStatus()))
                .map(p -> p.getServiceProviderId()).distinct().sorted().toList();
        if (providerIds.isEmpty() && job.getAssignedServiceProviderId() != null) providerIds = List.of(job.getAssignedServiceProviderId());
        if (providerIds.isEmpty()) throw new ConflictException("No assigned provider found for settlement");
        List<Long> recipients = providerIds.stream().map(id -> providers.findById(id)
                .orElseThrow(() -> new ConflictException("Provider not found")).getUserId()).distinct().sorted().toList();
        if (recipients.contains(op.getOwnerUserId())) throw new ConflictException("Customer cannot settle earnings to themselves");
        List<Long> allUsers = new ArrayList<>(recipients); allUsers.add(op.getOwnerUserId()); lockUsers(allUsers);
        BigDecimal fee = job.getPlatformFee() == null ? BigDecimal.ZERO : nonnegative(job.getPlatformFee(), op.getCurrencyCode());
        if (fee.compareTo(op.getAmount()) > 0) throw new ConflictException("Invalid platform fee");
        BigDecimal net = op.getAmount().subtract(fee);
        op.setPlatformFeePercentage(job.getPlatformFeePercentage());op.setPlatformFee(fee);op.setProviderEarnings(net);
        int scale = Currency.getInstance(op.getCurrencyCode()).getDefaultFractionDigits();
        BigDecimal share = net.divide(BigDecimal.valueOf(recipients.size()), scale, RoundingMode.DOWN);
        List<Posting> postings = new ArrayList<>();
        var payer=lockedWallet(op.getOwnerUserId(),op.getCurrencyCode());
        if(FundingModes.liveCard(payer.getFundingMode()))op.setFundingMode(payer.getFundingMode());
        postings.add(new Posting(payer, "RESERVED", op.getAmount().negate()));
        for (int i = 0; i < recipients.size(); i++) {
            BigDecimal value = i == recipients.size()-1 ? net.subtract(share.multiply(BigDecimal.valueOf(i))) : share;
            if (value.signum() > 0) postings.add(new Posting(lockedWallet(recipients.get(i), op.getCurrencyCode()), "PENDING", value));
        }
        if (fee.signum() > 0) postings.add(new Posting(null, "PLATFORM_FEE", fee));
        post(op, postings);
        op.setStatus("POSTED"); operations.save(op); job.setPaymentStatus("SETTLED"); jobs.save(job);
        audit.record(actorId, "WALLET_SETTLEMENT_APPROVED", "WALLET_OPERATION", op.getOperationId(), null, response(op));
        return response(op);
    }

    /** Internal completion hook. Payment proof is persisted by a verified gateway notice only. */
    @Transactional
    public Operation settleCardBooking(Long customerUserId,Long jobId) {return settleRequestBooking(customerUserId,jobId,false);}
    @Transactional
    public Operation settleRequestWalletBooking(Long customerUserId,Long jobId) {return settleRequestBooking(customerUserId,jobId,true);}
    private Operation settleRequestBooking(Long customerUserId,Long jobId,boolean walletPayment) {
        var request=bookingRequests.lockByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking request not found"));
        if(!customerUserId.equals(request.getUserId()))throw new ResourceNotFoundException("Booking not found");
        var job=job(jobId);
        var customer=customers.findByUserId(customerUserId).orElseThrow(() -> new ResourceNotFoundException("Customer not found"));
        if(!customer.getCustomerId().equals(job.getCustomerId()))throw new ResourceNotFoundException("Booking not found");
        String expectedMethod=walletPayment?"WALLET":"CARD";
        if(!expectedMethod.equals(job.getPaymentMethod()) || !"COMPLETED".equals(job.getJobStatus())
                || !"COMPLETED".equals(request.getStatus())
                || !(walletPayment?Set.of("RESERVED","SETTLED"):Set.of("PAID")).contains(request.getPaymentStatus()))
            throw new ConflictException("Settlement requires customer-confirmed completion and verified payment");
        WalletOperation reserved=null;
        String reference;
        String mode=request.getPaymentFundingMode();
        if(walletPayment) {
            reserved=reservation(jobId);requireReservationCurrency(job,reserved);
            if(!customerUserId.equals(reserved.getOwnerUserId()) || !"WALLET".equals(job.getPaymentMethod())
                    || !Objects.equals(mode,reserved.getFundingMode()) || !FundingModes.in(FundingModes.SPENDABLE,mode))
                throw new ConflictException("Wallet reservation funding proof does not match the booking");
            reference="WALLET_RESERVATION:"+reserved.getOperationId();
        } else {
            reference=request.getGatewayPaymentId();
            if(reference==null || paymentNotices.findByPaymentIdAndStatusCode(reference,"2")
                    .filter(n -> request.getRequestId().equals(n.getRequestId())).isEmpty()
                    || paymentNotices.findByPaymentIdAndStatusCode(reference,"-3").isPresent())
                throw new ConflictException("Verified successful card payment is required for settlement");
            if(!FundingModes.in(FundingModes.CARD_OR_MOCK,mode))
                throw new ConflictException("Payment environment is missing; merchant reconciliation is required");
            if("MOCK".equals(mode) && !reference.startsWith("MOCK-BR-"+request.getRequestId()+"-METHOD-"))
                throw new ConflictException("Synthetic card payment proof is required");
            if("MOCK".equals(mode) && !"MOCK".equalsIgnoreCase(selectedGateway == null ? paymentProvider : selectedGateway.name()))
                throw new ConflictException("Mock funds cannot be used outside mock mode");
        }
        String currency=currency(job.getCurrencyCode());
        BigDecimal gross=money(request.getQuotedAmount(),currency);
        if(gross.compareTo(money(job.getExpectedAmount(),currency))!=0 || gross.compareTo(money(job.getTotalAmount(),currency))!=0
                || !currency.equals(request.getCurrencyCode()) || job.getPlatformFeePercentage()==null
                || request.getPlatformFeePercentage()==null || job.getPlatformFee()==null || job.getProviderEarnings()==null)
            throw new ConflictException("Saved booking amounts or commission snapshot changed");
        // A customer's extra (Job.extraAmount) is part of the gross but goes wholly to the provider, outside the fee.
        BigDecimal extra=job.getExtraAmount()==null?BigDecimal.ZERO.setScale(2):money(job.getExtraAmount(),currency);
        if(extra.signum()<0 || extra.compareTo(gross)>0)throw new ConflictException("Saved booking extra amount is invalid");
        var base=com.jobhub.service.market.PlatformFeeService.allocate(gross.subtract(extra),job.getPlatformFeePercentage(),"SNAPSHOT");
        var split=new com.jobhub.service.market.PlatformFeeService.Allocation(base.percentage(),base.source(),base.platformFee(),
                base.providerEarnings().add(extra));
        if(split.percentage().compareTo(request.getPlatformFeePercentage())!=0
                || split.platformFee().compareTo(nonnegative(job.getPlatformFee(),currency))!=0
                || split.platformFee().compareTo(nonnegative(request.getPlatformFee(),currency))!=0
                || split.providerEarnings().compareTo(nonnegative(job.getProviderEarnings(),currency))!=0
                || split.providerEarnings().compareTo(nonnegative(request.getProviderEarnings(),currency))!=0)
            throw new ConflictException("Saved booking fee split does not reconcile");
        if(walletPayment && gross.compareTo(reserved.getAmount())!=0)throw new ConflictException("Wallet reserved amount changed");
        String settlementType=walletPayment?"WALLET_BOOKING_SETTLE":"CARD_BOOKING_SETTLE";
        String key="BOOKING:"+jobId+":SETTLE";
        var previous=operations.findLockedByOperationKey(key);
        if(previous.isPresent()) {
            var op=previous.get();
            if(!settlementType.equals(op.getType()) || !"POSTED".equals(op.getStatus())
                    || !"SETTLED".equals(job.getPaymentStatus()) || !reference.equals(op.getPaymentReference())
                    || !mode.equals(op.getFundingMode()) || !currency.equals(op.getCurrencyCode())
                    || gross.compareTo(op.getAmount())!=0 || split.platformFee().compareTo(op.getPlatformFee())!=0
                    || split.providerEarnings().compareTo(op.getProviderEarnings())!=0)
                throw new ConflictException("An incompatible settlement already exists");
            request.setSettlementStatus("POSTED");request.setSettlementOperationId(op.getOperationId());
            if(walletPayment)request.setPaymentStatus("SETTLED");
            return response(op);
        }
        if(!(walletPayment?"RESERVED":"PAID").equals(job.getPaymentStatus()))throw new ConflictException("Booking is not available for settlement");
        var assigned=jobProviders.findAllByJobIdOrderByJobProviderAssignmentIdAsc(jobId).stream()
                .filter(a -> Set.of("ASSIGNED","COMPLETED").contains(a.getStatus()))
                .map(a -> a.getServiceProviderId()).distinct().toList();
        if(job.getAssignedServiceProviderId()==null || assigned.size()>1
                || assigned.size()==1 && !assigned.get(0).equals(job.getAssignedServiceProviderId()))
            throw new ConflictException("Automatic request settlement supports one assigned provider");
        var provider=providers.findById(job.getAssignedServiceProviderId()).orElseThrow(() -> new ResourceNotFoundException("Provider not found"));
        if(customerUserId.equals(provider.getUserId()))throw new ConflictException("Customer cannot settle earnings to themselves");
        lockUsers(List.of(customerUserId,provider.getUserId()));
        var wallet=lockedWallet(provider.getUserId(),currency);
        Wallet payer=walletPayment?lockedWallet(customerUserId,currency):null;
        if(walletPayment && !FundingModes.sameEnvironment(mode,payer.getFundingMode()))throw new ConflictException("Wallet funding source changed");
        var op=operation(key,settlementType,customerUserId,job,gross,customerUserId,"PROCESSING");
        op.setFundingMode(mode);op.setPaymentReference(reference);op.setPlatformFeePercentage(split.percentage());
        op.setPlatformFee(split.platformFee());op.setProviderEarnings(split.providerEarnings());
        var postings=new ArrayList<Posting>();
        postings.add(walletPayment?new Posting(payer,"RESERVED",gross.negate()):
            new Posting(null,FundingModes.clearingAccount(mode),gross.negate()));
        postings.add(new Posting(wallet,"AVAILABLE",split.providerEarnings()));
        if(split.platformFee().signum()>0)postings.add(new Posting(null,
                FundingModes.platformFeeAccount(mode),split.platformFee()));
        post(op,postings);
        job.setPaymentStatus("SETTLED");jobs.save(job);
        request.setSettlementStatus("POSTED");request.setSettlementOperationId(op.getOperationId());
        if(walletPayment)request.setPaymentStatus("SETTLED");
        audit.record(customerUserId,walletPayment?"WALLET_REQUEST_BOOKING_SETTLED":"CARD_BOOKING_SETTLED","WALLET_OPERATION",op.getOperationId(),null,response(op));
        recoverProviderPenalties(provider.getUserId(),currency,null);
        return response(op);
    }

    /**
     * Internal cancellation hook for a cancelled, paid booking request. Moves the whole paid amount out of the
     * reservation (WALLET) or card clearing (CARD): refund to the customer's wallet, the provider's share to the
     * provider's wallet, the rest to platform fees. Idempotent per job.
     */
    @Transactional
    public Operation refundCancelledRequestBooking(Long customerUserId, Long jobId, BigDecimal refund,
                                                   BigDecimal providerShare, BigDecimal platformShare, Long actorId) {
        var request=bookingRequests.lockByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking request not found"));
        if(!customerUserId.equals(request.getUserId()))throw new ResourceNotFoundException("Booking not found");
        var job=job(jobId);
        String key="BOOKING:"+jobId+":CANCEL";
        var previous=operations.findLockedByOperationKey(key);
        if(previous.isPresent())return response(previous.get());
        if(!"CANCELLED".equals(job.getJobStatus()) || !"CANCELLED".equals(request.getStatus()))
            throw new ConflictException("Only a cancelled booking can be refunded");
        if(operations.findByOperationKey("BOOKING:"+jobId+":SETTLE").isPresent())
            throw new ConflictException("This booking was already settled");
        boolean walletPayment="WALLET".equals(job.getPaymentMethod());
        if(!walletPayment && !"CARD".equals(job.getPaymentMethod()))throw new ConflictException("Unsupported booking payment method");
        String currency=currency(job.getCurrencyCode());
        BigDecimal gross=money(job.getExpectedAmount(),currency);
        refund=nonnegative(refund,currency);providerShare=nonnegative(providerShare,currency);platformShare=nonnegative(platformShare,currency);
        if(refund.add(providerShare).add(platformShare).compareTo(gross)!=0)
            throw new IllegalStateException("Cancellation split does not add up to the paid amount");
        String mode;String reference;
        if(walletPayment) {
            if(!"RESERVED".equals(job.getPaymentStatus()))throw new ConflictException("Wallet booking funds are not reserved");
            var reserved=reservation(jobId);requireReservationCurrency(job,reserved);
            if(!customerUserId.equals(reserved.getOwnerUserId()) || gross.compareTo(reserved.getAmount())!=0)
                throw new ConflictException("Wallet reservation does not match the booking");
            mode=reserved.getFundingMode();reference="WALLET_RESERVATION:"+reserved.getOperationId();
        } else {
            if(!"PAID".equals(job.getPaymentStatus()))throw new ConflictException("Card payment is not confirmed");
            reference=request.getGatewayPaymentId();mode=request.getPaymentFundingMode();
            if(reference==null || paymentNotices.findByPaymentIdAndStatusCode(reference,"2")
                    .filter(n -> request.getRequestId().equals(n.getRequestId())).isEmpty()
                    || paymentNotices.findByPaymentIdAndStatusCode(reference,"-3").isPresent())
                throw new ConflictException("Verified successful card payment is required for a refund");
            if(!FundingModes.in(FundingModes.CARD_OR_MOCK,mode))
                throw new ConflictException("Payment environment is missing; merchant reconciliation is required");
            if("MOCK".equals(mode) && !"MOCK".equalsIgnoreCase(selectedGateway == null ? paymentProvider : selectedGateway.name()))
                throw new ConflictException("Mock funds cannot be used outside mock mode");
        }
        Long providerUserId=null;
        if(providerShare.signum()>0) {
            providerUserId=providers.findById(job.getAssignedServiceProviderId())
                    .orElseThrow(() -> new ResourceNotFoundException("Provider not found")).getUserId();
            if(customerUserId.equals(providerUserId))throw new ConflictException("Customer cannot receive provider earnings");
        }
        var locked=new ArrayList<Long>(List.of(customerUserId));if(providerUserId!=null)locked.add(providerUserId);
        lockUsers(locked);
        var customerWallet=lockedWallet(customerUserId,currency);
        var op=operation(key,walletPayment?"WALLET_BOOKING_CANCEL":"CARD_BOOKING_CANCEL",customerUserId,job,gross,actorId,"PROCESSING");
        op.setFundingMode(mode);op.setPaymentReference(reference);
        op.setPlatformFeePercentage(job.getPlatformFeePercentage());op.setPlatformFee(platformShare);op.setProviderEarnings(providerShare);
        var postings=new ArrayList<Posting>();
        postings.add(walletPayment?new Posting(customerWallet,"RESERVED",gross.negate()):
                new Posting(null,FundingModes.clearingAccount(mode),gross.negate()));
        if(refund.signum()>0)postings.add(new Posting(customerWallet,"AVAILABLE",refund));
        if(providerShare.signum()>0)postings.add(new Posting(lockedWallet(providerUserId,currency),"AVAILABLE",providerShare));
        if(platformShare.signum()>0)postings.add(new Posting(null,
                FundingModes.platformFeeAccount(mode),platformShare));
        post(op,postings);
        String status=refund.compareTo(gross)==0?"REFUNDED":refund.signum()==0?"CANCELLATION_SETTLED":"PARTIALLY_REFUNDED";
        job.setPaymentStatus(status);jobs.save(job);
        request.setPaymentStatus(status);request.setSettlementStatus("POSTED");request.setSettlementOperationId(op.getOperationId());
        audit.record(actorId,"BOOKING_CANCELLATION_REFUNDED","WALLET_OPERATION",op.getOperationId(),null,response(op));
        return response(op);
    }

    // ---------- provider cancellation penalties ----------

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jobhub.repository.job.ProviderPenaltyRepository penalties;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jobhub.service.customer.PenaltyHold penaltyHold;

    /**
     * Collects as much of an outstanding provider penalty as the provider's AVAILABLE balance allows: the customer's
     * share first (to their wallet), then the platform's. The rest stays OUTSTANDING. Never throws for a wallet that
     * cannot take part right now (inactive user, frozen wallet, other funding mode); it simply collects nothing.
     * Returns the amount collected.
     */
    @Transactional
    public BigDecimal collectProviderPenalty(Long penaltyId, Long actorId) {
        if (penalties == null) return BigDecimal.ZERO;
        var p = penalties.lockById(penaltyId).orElseThrow(() -> new ResourceNotFoundException("Penalty not found"));
        BigDecimal outstanding = p.outstanding();
        if (outstanding.signum() <= 0) return BigDecimal.ZERO;
        String currency = currency(p.getCurrencyCode());
        if (!activeUser(p.getProviderUserId())) return BigDecimal.ZERO;
        BigDecimal customerDue = p.getCustomerShareAmount().subtract(p.getCustomerPaidAmount()).max(BigDecimal.ZERO);
        boolean customerActive = customerDue.signum() > 0 && activeUser(p.getCustomerUserId());
        // Users first, then wallets: the same order as every other wallet operation.
        lockUsers(customerActive ? List.of(p.getProviderUserId(), p.getCustomerUserId()) : List.of(p.getProviderUserId()));
        var provider = wallets.lockOwned(p.getProviderUserId(), currency).orElse(null);
        if (provider == null || !"ACTIVE".equals(provider.getStatus()) || provider.getAvailableBalance() == null) return BigDecimal.ZERO;
        String mode = provider.getFundingMode();
        if (!FundingModes.in(FundingModes.CARD_OR_MOCK, mode)) return BigDecimal.ZERO;
        if (p.getFundingMode() != null && !FundingModes.sameEnvironment(p.getFundingMode(), mode)) return BigDecimal.ZERO;
        if ("MOCK".equals(mode) && !"MOCK".equalsIgnoreCase(selectedGateway == null ? paymentProvider : selectedGateway.name()))
            return BigDecimal.ZERO;
        BigDecimal take = outstanding.min(provider.getAvailableBalance()).setScale(2, RoundingMode.DOWN);
        if (take.signum() <= 0) return BigDecimal.ZERO;
        BigDecimal toCustomer = take.min(customerDue);
        Wallet customer = null;
        if (toCustomer.signum() > 0) {
            boolean usable = customerActive;
            if (usable) {
                customer = lockedWallet(p.getCustomerUserId(), currency);
                usable = "ACTIVE".equals(customer.getStatus()) && (!hasFunds(customer) || FundingModes.sameEnvironment(mode, customer.getFundingMode()));
            }
            if (!usable) {
                // Collect only the platform's part now; the customer's part waits for a later collection.
                customer = null;
                toCustomer = BigDecimal.ZERO;
                BigDecimal platformDue = outstanding.subtract(customerDue).max(BigDecimal.ZERO);
                take = take.min(platformDue);
                if (take.signum() <= 0) return BigDecimal.ZERO;
            }
        }
        BigDecimal toPlatform = take.subtract(toCustomer);
        var op = new WalletOperation();
        op.setOperationKey("PENALTY:" + p.getPenaltyId() + ":" + (p.getCollectionCount() + 1));
        op.setType("PROVIDER_PENALTY"); op.setOwnerUserId(p.getProviderUserId()); op.setJobId(p.getJobId());
        op.setCurrencyCode(currency); op.setAmount(take); op.setActorUserId(actorId); op.setStatus("PROCESSING");
        op.setFundingMode(mode); op.setPaymentReference("PENALTY:" + p.getPenaltyId());
        op = operations.save(op);
        var postings = new ArrayList<Posting>();
        postings.add(new Posting(provider, "AVAILABLE", take.negate()));
        if (toCustomer.signum() > 0) postings.add(new Posting(customer, "AVAILABLE", toCustomer));
        if (toPlatform.signum() > 0) postings.add(new Posting(null, platformFeeAccount(mode), toPlatform));
        post(op, postings);
        p.setCollectedAmount(p.getCollectedAmount().add(take));
        p.setCustomerPaidAmount(p.getCustomerPaidAmount().add(toCustomer));
        p.setCollectionCount(p.getCollectionCount() + 1);
        p.setLastOperationId(op.getOperationId());
        if (p.getFundingMode() == null) p.setFundingMode(mode);
        if (p.getCollectedAmount().compareTo(p.getPenaltyAmount()) >= 0) { p.setStatus("COLLECTED"); p.setCollectedAt(java.time.Instant.now()); }
        penalties.save(p);
        audit.record(actorId, "PROVIDER_PENALTY_COLLECTED", "PROVIDER_PENALTY", p.getPenaltyId(), null,
                Map.of("amount", take, "toCustomer", toCustomer, "toPlatform", toPlatform, "operationId", op.getOperationId()));
        return take;
    }

    /** Recovers a provider's outstanding penalties, oldest first, from their available balance. */
    @Transactional
    public void recoverProviderPenalties(Long providerUserId, String currency, Long actorId) {
        if (penalties == null) return;
        for (Long id : penalties.outstandingIds(providerUserId, currency(currency))) {
            if (collectProviderPenalty(id, actorId).signum() <= 0) break;
        }
        if (penaltyHold != null) penaltyHold.update(providerUserId);
    }

    @Transactional(readOnly = true)
    public BigDecimal outstandingPenalties(Long providerUserId, String currency) {
        if (penalties == null) return BigDecimal.ZERO;
        BigDecimal total = penalties.outstandingTotal(providerUserId, currency(currency));
        return total == null ? BigDecimal.ZERO : total;
    }

    /**
     * Waives a penalty. Anything already collected goes back to the provider from the platform fee account; the
     * customer keeps compensation already paid (the platform absorbs it).
     */
    @Transactional
    public com.jobhub.entity.job.ProviderPenalty waiveProviderPenalty(Long penaltyId, Long actorId, String reason) {
        if (penalties == null) throw new ConflictException("Penalties are not available");
        var p = penalties.lockById(penaltyId).orElseThrow(() -> new ResourceNotFoundException("Penalty not found"));
        if ("WAIVED".equals(p.getStatus())) return p;
        BigDecimal collected = p.getCollectedAmount();
        if (collected.signum() > 0) {
            String currency = currency(p.getCurrencyCode());
            lockUsers(List.of(p.getProviderUserId()));
            var provider = lockedWallet(p.getProviderUserId(), currency);
            var op = new WalletOperation();
            op.setOperationKey("PENALTY:" + p.getPenaltyId() + ":WAIVE");
            op.setType("PROVIDER_PENALTY_WAIVE"); op.setOwnerUserId(p.getProviderUserId()); op.setJobId(p.getJobId());
            op.setCurrencyCode(currency); op.setAmount(collected); op.setActorUserId(actorId); op.setStatus("PROCESSING");
            op.setFundingMode(p.getFundingMode()); op.setPaymentReference("PENALTY:" + p.getPenaltyId());
            op = operations.save(op);
            post(op, List.of(new Posting(null, platformFeeAccount(p.getFundingMode()), collected.negate()),
                    new Posting(provider, "AVAILABLE", collected)));
            p.setLastOperationId(op.getOperationId());
        }
        String old = p.getStatus();
        p.setStatus("WAIVED"); p.setWaivedByUserId(actorId); p.setWaiveReason(reason.trim()); p.setWaivedAt(java.time.Instant.now());
        penalties.save(p);
        audit.record(actorId, "PROVIDER_PENALTY_WAIVED", "PROVIDER_PENALTY", p.getPenaltyId(), Map.of("status", old),
                Map.of("status", "WAIVED", "returnedToProvider", collected, "reason", p.getWaiveReason()));
        return p;
    }

    private boolean activeUser(Long userId) {
        return users.findById(userId).filter(u -> "ACTIVE".equals(u.getStatus())).isPresent();
    }

    private static String platformFeeAccount(String mode) {
        return FundingModes.platformFeeAccount(mode);
    }

    /** Chargeback does not silently reverse already-earned/spent money; freeze it for finance review. */
    @Transactional
    public void freezeCardSettlement(Long customerUserId,Long jobId) {
        var request=bookingRequests.lockByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking request not found"));
        if(!customerUserId.equals(request.getUserId()) || !"CHARGEDBACK".equals(request.getPaymentStatus())
                || paymentNotices.findByPaymentIdAndStatusCode(request.getGatewayPaymentId(),"-3")
                        .filter(n -> request.getRequestId().equals(n.getRequestId())).isEmpty())
            throw new ConflictException("Verified chargeback is required");
        var op=operations.findLockedByOperationKey("BOOKING:"+jobId+":SETTLE");
        if(op.isEmpty() || !"CARD_BOOKING_SETTLE".equals(op.get().getType()) || !"POSTED".equals(op.get().getStatus())
                || op.get().getProviderEarnings().signum()==0)return;
        var job=job(jobId);var provider=providers.findById(job.getAssignedServiceProviderId()).orElseThrow();
        lockUsers(List.of(provider.getUserId()));
        var wallet=wallets.lockOwned(provider.getUserId(),currency(job.getCurrencyCode())).orElseThrow();
        if(!"FROZEN".equals(wallet.getStatus())) {
            String old=wallet.getStatus();wallet.setStatus("FROZEN");wallets.save(wallet);
            audit.record(null,"CARD_SETTLEMENT_CHARGEBACK_REVIEW","WALLET",wallet.getWalletId(),
                    Map.of("status",old),Map.of("status","FROZEN","jobId",jobId,"operationId",op.get().getOperationId()));
        }
    }

    private void post(WalletOperation op, List<Posting> postings) {
        currency(op.getCurrencyCode());
        if (postings.stream().map(Posting::delta).reduce(BigDecimal.ZERO, BigDecimal::add).signum() != 0) {
            throw new IllegalStateException("Unbalanced wallet operation");
        }
        var affected = postings.stream().map(Posting::wallet).filter(Objects::nonNull).distinct().toList();
        String explicitFunding=op.getFundingMode();
        boolean cardFunds=FundingModes.card(explicitFunding);
        boolean mockPosting = "MOCK".equals(explicitFunding) || !cardFunds && affected.stream().anyMatch(w -> "MOCK".equals(w.getFundingMode()));
        if(mockPosting && !"MOCK".equalsIgnoreCase(selectedGateway == null ? paymentProvider : selectedGateway.name()))
            throw new ConflictException("Mock funds cannot be used outside mock mode");
        for (var wallet : affected) {
            if(cardFunds && !FundingModes.sameEnvironment(explicitFunding,wallet.getFundingMode()) && hasFunds(wallet))
                throw new ConflictException("Sandbox, live card and other wallet funds cannot be mixed");
            if (mockPosting && !"MOCK".equals(wallet.getFundingMode()) && (bucket(wallet,"AVAILABLE").signum()!=0
                    || bucket(wallet,"RESERVED").signum()!=0 || bucket(wallet,"PENDING").signum()!=0)) {
                throw new ConflictException("Mock and non-mock funds cannot be mixed in settlement");
            }
            if (!cardFunds && "MOCK".equals(wallet.getFundingMode()) && !"MOCK".equalsIgnoreCase(selectedGateway == null ? paymentProvider : selectedGateway.name())) {
                throw new ConflictException("Mock funds cannot be used outside mock mode");
            }
            if (!op.getCurrencyCode().equals(wallet.getCurrencyCode())) throw new ConflictException("Cross-currency wallet posting is forbidden");
            if (!"ACTIVE".equals(wallet.getStatus())) throw new ConflictException("Wallet is not active");
            var totals = totals(wallet);
            if (!matches(wallet.getAvailableBalance(), totals.get("AVAILABLE")) || !matches(wallet.getReservedBalance(), totals.get("RESERVED"))
                    || !matches(wallet.getPendingBalance(), totals.get("PENDING"))) throw new ConflictException("Wallet reconciliation failed; funds are blocked");
        }
        // Preflight every bucket before changing a managed entity or persisting entries.
        for (var p : postings) {
            if (p.wallet() == null) continue;
            BigDecimal after = bucket(p.wallet(), p.bucket()).add(p.delta());
            if (after.signum() < 0) throw new ConflictException("Insufficient " + p.bucket().toLowerCase() + " balance");
            if (after.compareTo(LIMIT) > 0) throw new ConflictException("Wallet limit exceeded");
        }
        if (mockPosting) affected.forEach(w -> w.setFundingMode("MOCK"));
        if(cardFunds)affected.forEach(w -> w.setFundingMode(explicitFunding));
        if(mockPosting && op.getFundingMode()==null)op.setFundingMode("MOCK");
        for (var p : postings) {
            var entry = new WalletLedgerEntry(); entry.setOperationId(op.getOperationId());
            entry.setCurrencyCode(op.getCurrencyCode()); entry.setDelta(p.delta()); entry.setBucket(p.bucket());
            if (p.wallet() != null) {
                var wallet = p.wallet(); BigDecimal before = bucket(wallet, p.bucket()), after = before.add(p.delta());
                entry.setWalletId(wallet.getWalletId()); entry.setAccountKey("WALLET:" + wallet.getWalletId());
                entry.setBalanceBefore(before); entry.setBalanceAfter(after); setBucket(wallet, p.bucket(), after); wallets.save(wallet);
            } else entry.setAccountKey("SYSTEM:" + p.bucket() + ":" + op.getCurrencyCode());
            ledger.save(entry);
        }
        op.setStatus("POSTED"); operations.save(op);
        audit.record(op.getActorUserId(), "WALLET_POSTED", "WALLET_OPERATION", op.getOperationId(), null, response(op));
    }
    private Map<String, BigDecimal> totals(Wallet wallet) {
        Map<String, BigDecimal> totals = new HashMap<>();
        for (String bucket : List.of("AVAILABLE", "RESERVED", "PENDING")) totals.put(bucket, BigDecimal.ZERO);
        for (var entry : ledger.lockCurrentEntries(wallet.getWalletId())) {
            if (!wallet.getCurrencyCode().equals(entry.getCurrencyCode()) || !totals.containsKey(entry.getBucket())) {
                throw new ConflictException("Invalid wallet ledger currency or bucket");
            }
            totals.merge(entry.getBucket(), entry.getDelta(), BigDecimal::add);
        }
        return totals;
    }
    private WalletOperation reservation(Long jobId) {
        return operations.findByOperationKey("BOOKING:" + jobId + ":RESERVE").filter(o -> "POSTED".equals(o.getStatus()))
                .orElseThrow(() -> new ConflictException("Wallet reservation not found"));
    }
    private void requireReservationCurrency(Job job, WalletOperation reservation) {
        if (!reservation.getCurrencyCode().equals(job.getCurrencyCode())) throw new ConflictException("Reserved booking currency changed");
    }
    private WalletOperation operation(String key, String type, Long owner, Job job, BigDecimal amount, Long actor, String status) {
        var op = new WalletOperation(); op.setOperationKey(key); op.setType(type); op.setOwnerUserId(owner);
        op.setJobId(job.getJobId()); op.setCurrencyCode(currency(job.getCurrencyCode())); op.setAmount(amount);
        op.setActorUserId(actor); op.setStatus(status); return operations.save(op);
    }
    private Wallet lockedWallet(Long userId, String currency) {
        currency(currency);
        return wallets.lockOwned(userId, currency).orElseGet(() -> {
            var wallet = new Wallet(); wallet.setUserId(userId); wallet.setCurrencyCode(currency); wallet.setStatus("ACTIVE");
            wallet.setAvailableBalance(BigDecimal.ZERO); wallet.setPendingBalance(BigDecimal.ZERO); wallet.setReservedBalance(BigDecimal.ZERO);
            wallet.setFundingMode("UNFUNDED");
            return wallets.save(wallet);
        });
    }
    private void requireLegacyBooking(Long jobId) {
        if(bookingRequests.findByJobId(jobId).isPresent())
            throw new ConflictException("Use the booking-request confirmation and completion flow for this booking");
    }
    private Wallet owned(Long userId, String currency) {
        return wallets.findByUserIdAndCurrencyCode(userId, currency).orElseThrow(() -> new ResourceNotFoundException("Wallet not found"));
    }
    private Job job(Long id) {
        var job = jobs.lockPaymentJob(id).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        currency(job.getCurrencyCode());
        return job;
    }
    private void lockUsers(List<Long> ids) {
        ids.stream().distinct().sorted().forEach(id -> users.lockById(id).filter(u -> "ACTIVE".equals(u.getStatus()))
                .orElseThrow(() -> new ConflictException("Wallet owner is not active")));
    }
    public static String currency(String value) {
        if (!"LKR".equals(value)) throw new IllegalArgumentException("Only LKR is supported for payments and wallets in this release");
        if (value == null || !value.matches("[A-Z]{3}")) throw new IllegalArgumentException("Use an uppercase ISO currency code");
        try { if (Currency.getInstance(value).getDefaultFractionDigits() < 0 || Currency.getInstance(value).getDefaultFractionDigits() > 4) throw new IllegalArgumentException(); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Unsupported wallet currency"); }
        return value;
    }
    public static BigDecimal money(BigDecimal amount, String currency) {
        BigDecimal value = nonnegative(amount, currency);
        if (value.signum() == 0) throw new IllegalArgumentException("Amount must be positive");
        return value;
    }
    private static BigDecimal nonnegative(BigDecimal amount, String currency) {
        if (amount == null || amount.signum() < 0 || amount.compareTo(LIMIT) > 0) throw new IllegalArgumentException("Invalid amount");
        try { return amount.setScale(Currency.getInstance(currency(currency)).getDefaultFractionDigits(), RoundingMode.UNNECESSARY); }
        catch (ArithmeticException e) { throw new IllegalArgumentException("Amount has too many fractional digits"); }
    }
    private boolean currencyEquals(String actual, String expected) { return expected.equals(actual); }
    private boolean hasFunds(Wallet wallet){return bucket(wallet,"AVAILABLE").signum()!=0 || bucket(wallet,"RESERVED").signum()!=0 || bucket(wallet,"PENDING").signum()!=0;}
    private boolean matches(BigDecimal value, BigDecimal expected) { return value != null && value.compareTo(expected) == 0; }
    private BigDecimal bucket(Wallet w, String bucket) {
        BigDecimal value = switch (bucket) { case "AVAILABLE" -> w.getAvailableBalance(); case "RESERVED" -> w.getReservedBalance(); case "PENDING" -> w.getPendingBalance(); default -> throw new IllegalStateException("Invalid bucket"); };
        if (value == null) throw new ConflictException("Legacy wallet needs ledger migration"); return value;
    }
    private void setBucket(Wallet w, String bucket, BigDecimal value) {
        switch (bucket) { case "AVAILABLE" -> w.setAvailableBalance(value); case "RESERVED" -> w.setReservedBalance(value); case "PENDING" -> w.setPendingBalance(value); default -> throw new IllegalStateException(); }
    }
    private Balance balance(Wallet w) { return new Balance(w.getWalletId(), w.getCurrencyCode(), w.getAvailableBalance(), w.getReservedBalance(), w.getPendingBalance(), w.getStatus(), w.getFundingMode()); }
    private Operation response(WalletOperation op) { return new Operation(op.getOperationId(),op.getType(),op.getJobId(),op.getCurrencyCode(),op.getAmount(),op.getStatus(),
            op.getPlatformFeePercentage(),op.getPlatformFee(),op.getProviderEarnings(),op.getFundingMode(),op.getPaymentReference()); }
    private record Posting(Wallet wallet, String bucket, BigDecimal delta) {}
}


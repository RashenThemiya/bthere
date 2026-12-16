package com.jobhub.service.account;

import com.jobhub.dto.account.AccountApi.Blocker;
import com.jobhub.dto.account.AccountApi.Deletion;
import com.jobhub.dto.account.AccountApi.DeletionRequest;
import com.jobhub.entity.account.AccountDeletionRequest;
import com.jobhub.entity.auth.User;
import com.jobhub.exception.AccountDeletionBlockedException;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.account.AccountDeletionQueries;
import com.jobhub.repository.account.AccountDeletionRequestRepository;
import com.jobhub.repository.auth.UserAuthProviderRepository;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.auth.UserSessionRepository;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.repository.finance.PaymentInstrumentRepository;
import com.jobhub.repository.provider.ProviderPersonalAddressRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.service.finance.BankAccountService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Account deletion: request → PENDING for the waiting period (account stays usable, cancel any time) → the worker
 * anonymises the account once the period has passed and nothing blocks it. Booking, payment, ledger, rating, chat
 * and support records are kept for retention; personal identifiers on the account and profiles are removed.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountDeletionService {
    public static final String PENDING = "PENDING", CANCELLED = "CANCELLED", COMPLETED = "COMPLETED";

    private final AccountDeletionRequestRepository requests;
    private final AccountDeletionQueries queries;
    private final UserRepository users;
    private final UserAuthProviderRepository authProviders;
    private final UserSessionRepository sessions;
    private final CustomerRepository customers;
    private final ServiceProviderRepository providers;
    private final ProviderPersonalAddressRepository personalAddresses;
    private final PaymentInstrumentRepository instruments;
    private final BankAccountService bankAccounts;
    private final Reauthentication reauthentication;

    @Value("${account.deletion.waiting-days:7}") int waitingDays = 7;

    @Transactional(readOnly = true)
    public Deletion status(Long userId) {
        List<Blocker> blockers = blockers(userId);
        return requests.findFirstByUserIdOrderByRequestIdDesc(userId)
                .map(r -> view(r, blockers))
                .orElseGet(() -> new Deletion("NONE", null, null, null, null, waitingDays, blockers.isEmpty(), blockers));
    }

    /** A wrong password is recorded for throttling, so a 400 does not roll back. */
    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public Deletion request(Long userId, DeletionRequest in, String ip, String userAgent) {
        User user = queries.lockUser(userId);
        if (user == null) throw new ResourceNotFoundException("User not found");
        if (requests.existsByUserIdAndStatus(userId, PENDING)) {
            throw new ConflictException("Account deletion has already been requested", "ACCOUNT_DELETION_ALREADY_REQUESTED");
        }
        reauthentication.verify(user, in.currentPassword(), ip, userAgent);
        List<Blocker> blockers = blockers(userId);
        if (!blockers.isEmpty()) throw new AccountDeletionBlockedException(blockers);

        LocalDateTime now = LocalDateTime.now();
        AccountDeletionRequest r = new AccountDeletionRequest();
        r.setUserId(userId);
        r.setStatus(PENDING);
        r.setReason(in.reason() == null || in.reason().isBlank() ? null : in.reason().trim());
        r.setRequestedAt(now);
        r.setScheduledFor(now.plusDays(waitingDays));
        r = requests.save(r);
        // A provider awaiting deletion must not receive new bookings; matching skips UNAVAILABLE providers.
        providers.findByUserId(userId).ifPresent(p -> {
            p.setAvailabilityStatus("UNAVAILABLE");
            providers.save(p);
        });
        return view(r, List.of());
    }

    @Transactional
    public Deletion cancel(Long userId) {
        queries.lockUser(userId);
        AccountDeletionRequest r = requests.findFirstByUserIdOrderByRequestIdDesc(userId)
                .filter(x -> PENDING.equals(x.getStatus()))
                .orElseThrow(() -> new ConflictException("There is no pending account deletion request", "ACCOUNT_DELETION_NOT_PENDING"));
        r.setStatus(CANCELLED);
        r.setCancelledAt(LocalDateTime.now());
        requests.save(r);
        return view(r, blockers(userId));
    }

    /** True while the user has a PENDING deletion request (a provider then cannot become available). */
    @Transactional(readOnly = true)
    public boolean pending(Long userId) {
        return requests.existsByUserIdAndStatus(userId, PENDING);
    }

    /** Worker step for one due request; runs in its own transaction. */
    @Transactional
    public void processDue(Long requestId, Long userId) {
        // Match request/cancel's user -> deletion-request lock order. The worker
        // supplies the user ID from its scan so this transaction does not start a
        // MySQL repeatable-read snapshot before acquiring the user lock.
        User user = queries.lockUser(userId);
        if (user == null) return;
        AccountDeletionRequest r = requests.lockById(requestId).orElse(null);
        LocalDateTime now = LocalDateTime.now();
        if (r == null || !java.util.Objects.equals(r.getUserId(), userId)
                || !PENDING.equals(r.getStatus()) || r.getScheduledFor().isAfter(now)) return;
        List<Blocker> blockers = blockers(r.getUserId());
        if (!blockers.isEmpty()) {
            r.setLastBlockedAt(now);
            String codes = String.join(",", blockers.stream().map(Blocker::code).toList());
            r.setLastBlockers(codes.length() > 255 ? codes.substring(0, 255) : codes);
            requests.save(r);
            return;
        }
        anonymise(user, now);
        r.setStatus(COMPLETED);
        r.setCompletedAt(now);
        r.setReason(null);
        requests.save(r);
        log.info("Account deletion request {} completed for user {}", r.getRequestId(), user.getUserId());
    }

    List<Blocker> blockers(Long userId) {
        List<Blocker> list = new ArrayList<>();
        add(list, "ACTIVE_BOOKINGS", queries.activeCustomerBookings(userId) + queries.activeProviderBookings(userId),
                "Finish or cancel your active bookings");
        add(list, "OPEN_BOOKING_REQUESTS", queries.openBookingRequests(userId), "Wait for or cancel your open booking requests");
        add(list, "WALLET_BALANCE", queries.fundedWallets(userId), "Withdraw or use your wallet balance");
        add(list, "PENDING_PAYMENTS", queries.pendingPayments(userId), "Wait for your pending payments or withdrawals to finish");
        add(list, "OPEN_NO_SHOW_CLAIMS", queries.openNoShowClaims(userId), "Wait for your open no-show complaints to be decided");
        add(list, "OUTSTANDING_PENALTIES", queries.outstandingPenalties(userId), "Settle your outstanding penalties");
        return list;
    }

    private static void add(List<Blocker> list, String code, long count, String message) {
        if (count > 0) list.add(new Blocker(code, count, message));
    }

    private void anonymise(User user, LocalDateTime now) {
        Long userId = user.getUserId();
        user.setUsername("deleted-" + userId);
        user.setEmail(null);
        user.setPhoneNumber(null);
        user.setPasswordHash(null);
        user.setEmailVerified(false);
        user.setPhoneVerified(false);
        user.setStatus("DELETED");
        users.save(user);

        authProviders.deleteAll(authProviders.findAllByUserId(userId));
        var open = sessions.findAllByUserIdAndRevokedAtIsNull(userId);
        open.forEach(s -> s.setRevokedAt(now));
        sessions.saveAll(open);
        queries.deleteDevices(userId);
        queries.deleteNotifications(userId);
        queries.deleteVerificationTokens(userId);

        for (var method : queries.paymentInstruments(userId)) {
            if (BankAccountService.PROVIDER.equals(method.getProvider())) bankAccounts.deleteDetail(method.getMethodId());
            instruments.delete(method);
        }

        customers.findByUserId(userId).ifPresent(c -> {
            c.setFirstName("Deleted");
            c.setLastName("User");
            c.setProfilePhoto(null);
            c.setAddressLine1(null);
            c.setAddressLine2(null);
            c.setCity(null);
            c.setDistrict(null);
            c.setProvince(null);
            c.setPostalCode(null);
            c.setStatus("DELETED");
            customers.save(c);
        });
        providers.findByUserId(userId).ifPresent(p -> {
            p.setFirstName("Deleted");
            p.setLastName("User");
            p.setNicNumber(null);
            p.setPassportNumber(null);
            p.setDateOfBirth(null);
            p.setGender(null);
            p.setProfilePhoto(null);
            p.setBio(null);
            p.setAvailabilityStatus("UNAVAILABLE");
            p.setStatus("DELETED");
            providers.save(p);
            personalAddresses.findById(p.getServiceProviderId()).ifPresent(personalAddresses::delete);
        });
    }

    private Deletion view(AccountDeletionRequest r, List<Blocker> blockers) {
        boolean pending = PENDING.equals(r.getStatus());
        return new Deletion(r.getStatus(), r.getRequestId(), AccountSecurityService.instant(r.getRequestedAt()),
                pending ? AccountSecurityService.instant(r.getScheduledFor()) : null,
                AccountSecurityService.instant(r.getCancelledAt()), waitingDays, !pending && blockers.isEmpty(), blockers);
    }
}

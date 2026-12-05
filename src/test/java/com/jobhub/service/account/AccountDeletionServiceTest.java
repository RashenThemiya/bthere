package com.jobhub.service.account;

import com.jobhub.dto.account.AccountApi.DeletionRequest;
import com.jobhub.entity.account.AccountDeletionRequest;
import com.jobhub.entity.auth.User;
import com.jobhub.entity.auth.UserSession;
import com.jobhub.entity.customer.Customer;
import com.jobhub.entity.finance.PaymentInstrument;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.exception.AccountDeletionBlockedException;
import com.jobhub.exception.ConflictException;
import com.jobhub.repository.account.AccountDeletionQueries;
import com.jobhub.repository.account.AccountDeletionRequestRepository;
import com.jobhub.repository.auth.LoginHistoryRepository;
import com.jobhub.repository.auth.UserAuthProviderRepository;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.auth.UserSessionRepository;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.repository.finance.PaymentInstrumentRepository;
import com.jobhub.repository.provider.ProviderPersonalAddressRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.service.finance.BankAccountService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AccountDeletionServiceTest {
    @Mock AccountDeletionRequestRepository requests;
    @Mock AccountDeletionQueries queries;
    @Mock UserRepository users;
    @Mock UserAuthProviderRepository authProviders;
    @Mock UserSessionRepository sessions;
    @Mock CustomerRepository customers;
    @Mock ServiceProviderRepository providers;
    @Mock ProviderPersonalAddressRepository addresses;
    @Mock PaymentInstrumentRepository instruments;
    @Mock BankAccountService bankAccounts;
    @Mock PasswordEncoder encoder;
    @Mock LoginHistoryRepository history;
    AccountDeletionService service;
    User user;
    ServiceProvider provider;

    @BeforeEach
    void setUp() {
        service = new AccountDeletionService(requests, queries, users, authProviders, sessions, customers, providers,
                addresses, instruments, bankAccounts, new Reauthentication(encoder, history));
        user = new User(); user.setUserId(8L); user.setUsername("nimal"); user.setEmail("n@example.com");
        user.setPhoneNumber("+94771234567"); user.setPasswordHash("hash"); user.setStatus("ACTIVE");
        when(queries.lockUser(8L)).thenReturn(user);
        when(encoder.matches("secret", "hash")).thenReturn(true);
        provider = new ServiceProvider(); provider.setServiceProviderId(14L); provider.setUserId(8L);
        provider.setFirstName("Nimal"); provider.setNicNumber("901234567V"); provider.setAvailabilityStatus("AVAILABLE");
        when(providers.findByUserId(8L)).thenReturn(Optional.of(provider));
        when(requests.save(any())).thenAnswer(i -> { AccountDeletionRequest r = i.getArgument(0); if (r.getRequestId() == null) r.setRequestId(1L); return r; });
    }

    @Test
    void requestSchedulesSevenDaysAndMakesProviderUnavailable() {
        var result = service.request(8L, new DeletionRequest(" moving abroad ", "secret"), null, null);
        assertThat(result.status()).isEqualTo("PENDING");
        assertThat(result.waitingPeriodDays()).isEqualTo(7);
        assertThat(result.scheduledFor()).isAfter(result.requestedAt().plusSeconds(7 * 86400 - 5));
        assertThat(provider.getAvailabilityStatus()).isEqualTo("UNAVAILABLE");
        assertThat(user.getStatus()).isEqualTo("ACTIVE");
    }

    @Test
    void blockersAreListedAndNothingIsSaved() {
        when(queries.activeProviderBookings(8L)).thenReturn(2L);
        when(queries.fundedWallets(8L)).thenReturn(1L);
        assertThatThrownBy(() -> service.request(8L, new DeletionRequest(null, "secret"), null, null))
                .isInstanceOfSatisfying(AccountDeletionBlockedException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("ACCOUNT_DELETION_BLOCKED");
                    assertThat(e.getBlockers()).extracting("code").containsExactly("ACTIVE_BOOKINGS", "WALLET_BALANCE");
                    assertThat(e.getBlockers().get(0).count()).isEqualTo(2);
                });
        verify(requests, never()).save(any());
    }

    @Test
    void passwordAndDuplicateRules() {
        assertThatThrownBy(() -> service.request(8L, new DeletionRequest(null, null), null, null))
                .extracting("code").isEqualTo("CURRENT_PASSWORD_REQUIRED");
        when(requests.existsByUserIdAndStatus(8L, "PENDING")).thenReturn(true);
        assertThatThrownBy(() -> service.request(8L, new DeletionRequest(null, "secret"), null, null))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("ACCOUNT_DELETION_ALREADY_REQUESTED");
    }

    @Test
    void cancelOnlyWhilePending() {
        when(requests.findFirstByUserIdOrderByRequestIdDesc(8L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.cancel(8L)).extracting("code").isEqualTo("ACCOUNT_DELETION_NOT_PENDING");
        AccountDeletionRequest r = pending(LocalDateTime.now().plusDays(3));
        when(requests.findFirstByUserIdOrderByRequestIdDesc(8L)).thenReturn(Optional.of(r));
        var result = service.cancel(8L);
        assertThat(result.status()).isEqualTo("CANCELLED");
        assertThat(result.canRequest()).isTrue();
    }

    @Test
    void dueRequestWithBlockersStaysPending() {
        AccountDeletionRequest r = pending(LocalDateTime.now().minusMinutes(1));
        when(requests.lockById(1L)).thenReturn(Optional.of(r));
        when(queries.openBookingRequests(8L)).thenReturn(1L);
        service.processDue(1L, 8L);
        assertThat(r.getStatus()).isEqualTo("PENDING");
        assertThat(r.getLastBlockers()).isEqualTo("OPEN_BOOKING_REQUESTS");
        assertThat(user.getEmail()).isEqualTo("n@example.com");
    }

    @Test
    void workerLocksUserBeforeRequestAndIgnoresStaleOwnership() {
        AccountDeletionRequest r = pending(LocalDateTime.now().minusMinutes(1));
        r.setUserId(9L);
        when(requests.lockById(1L)).thenReturn(Optional.of(r));

        service.processDue(1L, 8L);

        var order = inOrder(queries, requests);
        order.verify(queries).lockUser(8L);
        order.verify(requests).lockById(1L);
        verify(users, never()).save(any());
        assertThat(r.getStatus()).isEqualTo("PENDING");
    }

    @Test
    void notYetDueIsIgnored() {
        AccountDeletionRequest r = pending(LocalDateTime.now().plusHours(1));
        when(requests.lockById(1L)).thenReturn(Optional.of(r));
        service.processDue(1L, 8L);
        assertThat(r.getStatus()).isEqualTo("PENDING");
        verify(users, never()).save(any());
    }

    @Test
    void dueRequestAnonymisesAccount() {
        AccountDeletionRequest r = pending(LocalDateTime.now().minusMinutes(1));
        r.setReason("private reason");
        when(requests.lockById(1L)).thenReturn(Optional.of(r));
        UserSession s = new UserSession(); s.setSessionId(4L);
        when(sessions.findAllByUserIdAndRevokedAtIsNull(8L)).thenReturn(List.of(s));
        Customer c = new Customer(); c.setFirstName("Nimal"); c.setAddressLine1("12 Lake Road");
        when(customers.findByUserId(8L)).thenReturn(Optional.of(c));
        PaymentInstrument bank = new PaymentInstrument(); bank.setMethodId(30L); bank.setProvider(BankAccountService.PROVIDER);
        when(queries.paymentInstruments(8L)).thenReturn(List.of(bank));

        service.processDue(1L, 8L);

        assertThat(r.getStatus()).isEqualTo("COMPLETED");
        assertThat(r.getReason()).isNull();
        assertThat(user.getStatus()).isEqualTo("DELETED");
        assertThat(user.getUsername()).isEqualTo("deleted-8");
        assertThat(user.getEmail()).isNull();
        assertThat(user.getPhoneNumber()).isNull();
        assertThat(user.getPasswordHash()).isNull();
        assertThat(s.getRevokedAt()).isNotNull();
        assertThat(provider.getNicNumber()).isNull();
        assertThat(provider.getStatus()).isEqualTo("DELETED");
        assertThat(c.getAddressLine1()).isNull();
        verify(bankAccounts).deleteDetail(30L);
        verify(instruments).delete(bank);
        verify(queries).deleteDevices(8L);
        verify(queries).deleteVerificationTokens(8L);
    }

    private AccountDeletionRequest pending(LocalDateTime scheduledFor) {
        AccountDeletionRequest r = new AccountDeletionRequest();
        r.setRequestId(1L); r.setUserId(8L); r.setStatus("PENDING");
        r.setRequestedAt(scheduledFor.minusDays(7)); r.setScheduledFor(scheduledFor);
        return r;
    }
}

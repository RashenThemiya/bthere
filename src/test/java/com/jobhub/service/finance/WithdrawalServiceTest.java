package com.jobhub.service.finance;

import com.jobhub.dto.customer.GatewayApi.Method;
import com.jobhub.dto.customer.WithdrawalsApi.MarkPaid;
import com.jobhub.dto.customer.WithdrawalsApi.Reject;
import com.jobhub.entity.auth.User;
import com.jobhub.entity.finance.GatewayIntent;
import com.jobhub.entity.finance.PaymentInstrument;
import com.jobhub.entity.finance.WalletWithdrawal;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.MockPaymentGateway;
import com.jobhub.payments.PaymentGateway;
import com.jobhub.payments.UnconfiguredPaymentGateway;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.repository.finance.*;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.service.audit.AuditService;
import com.jobhub.service.engagement.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.math.BigDecimal;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WithdrawalServiceTest {
    @Mock GatewayIntentRepository intents;
    @Mock WalletWithdrawalRepository withdrawals;
    @Mock PaymentInstrumentRepository instruments;
    @Mock WalletRepository walletRows;
    @Mock WalletService wallets;
    @Mock BankAccountService bankAccounts;
    @Mock UserRepository users;
    @Mock CustomerRepository customers;
    @Mock ServiceProviderRepository providers;
    @Mock NotificationService notifications;
    @Mock AuditService audit;

    final Map<Long, GatewayIntent> savedIntents = new HashMap<>();
    final Map<Long, WalletWithdrawal> savedRows = new HashMap<>();
    PaymentInstrument bank;

    WithdrawalService service(PaymentGateway gateway) {
        return new WithdrawalService(intents, withdrawals, instruments, walletRows, wallets, bankAccounts, gateway, users,
                customers, providers, notifications, audit, new BigDecimal("1000"));
    }

    @BeforeEach void setup() {
        lenient().when(users.lockById(anyLong())).thenAnswer(i -> {
            var u = new User(); u.setUserId(i.getArgument(0)); u.setStatus("ACTIVE"); return Optional.of(u);
        });
        lenient().when(intents.save(any())).thenAnswer(i -> {
            GatewayIntent x = i.getArgument(0);
            if (x.getIntentId() == null) x.setIntentId((long) savedIntents.size() + 50);
            savedIntents.put(x.getIntentId(), x); return x;
        });
        lenient().when(intents.findById(anyLong())).thenAnswer(i -> Optional.ofNullable(savedIntents.get(i.getArgument(0))));
        lenient().when(intents.findAllById(any())).thenAnswer(i -> {
            List<GatewayIntent> out = new ArrayList<>();
            ((Iterable<Long>) i.getArgument(0)).forEach(id -> { if (savedIntents.containsKey(id)) out.add(savedIntents.get(id)); });
            return out;
        });
        lenient().when(intents.findByUserIdAndProviderAndRequestKey(anyLong(), eq(WithdrawalService.PROVIDER), anyString()))
                .thenAnswer(i -> savedIntents.values().stream().filter(x -> x.getUserId().equals(i.getArgument(0))
                        && x.getRequestKey().equals(i.getArgument(2))).findFirst());
        lenient().when(withdrawals.save(any())).thenAnswer(i -> { WalletWithdrawal w = i.getArgument(0); savedRows.put(w.getIntentId(), w); return w; });
        lenient().when(withdrawals.findById(anyLong())).thenAnswer(i -> Optional.ofNullable(savedRows.get(i.getArgument(0))));
        lenient().when(withdrawals.lockById(anyLong())).thenAnswer(i -> Optional.ofNullable(savedRows.get(i.getArgument(0))));
        lenient().when(wallets.withdrawalPosting(anyLong(), anyString(), any(), anyLong(), anyString(), any(), anyLong(), any()))
                .thenReturn("GENIE");
        bank = new PaymentInstrument(); bank.setMethodId(9L); bank.setUserId(25L); bank.setProvider(BankAccountService.PROVIDER);
        bank.setType(BankAccountService.TYPE); bank.setStatus(BankAccountService.VERIFIED);
        lenient().when(instruments.findById(9L)).thenReturn(Optional.of(bank));
        lenient().when(instruments.findAllByMethodIdIn(any())).thenReturn(List.of(bank));
        lenient().when(bankAccounts.methods(any())).thenReturn(List.of(new Method(9L, "BANK_ACCOUNT", "BOC •••• 4567", null, "VERIFIED")));
    }

    @Test void requestHoldsTheAmountOnceAndCreatesAProcessingWithdrawal() {
        var service = service(new UnconfiguredPaymentGateway("GENIE"));
        var first = service.request(25L, "LKR", new BigDecimal("2000"), 9L, "w-1");
        var again = service.request(25L, "LKR", new BigDecimal("2000"), 9L, "w-1");
        assertThat(again.intentId()).isEqualTo(first.intentId());
        assertThat(first.status()).isEqualTo("PENDING");
        verify(wallets, times(1)).withdrawalPosting(25L, "LKR", new BigDecimal("2000.00"), first.intentId(),
                "WITHDRAW_RESERVE", null, 25L, null);
        verify(bankAccounts, times(1)).requireWithdrawable(bank, "LKR");
        var intent = savedIntents.get(first.intentId());
        assertThat(intent.getProvider()).isEqualTo("MANUAL_PAYOUT");
        assertThat(intent.getPurpose()).isEqualTo("WITHDRAWAL");
        var row = savedRows.get(first.intentId());
        assertThat(row.getStatus()).isEqualTo("PROCESSING");
        assertThat(row.getAccountType()).isEqualTo("CUSTOMER");
        assertThat(row.getFundingMode()).isEqualTo("GENIE");
        assertThatThrownBy(() -> service.request(25L, "LKR", new BigDecimal("3000"), 9L, "w-1"))
                .isInstanceOf(ConflictException.class).hasMessageContaining("Idempotency key");
        assertThat(service.mine(25L, first.intentId()).bankAccountLabel()).isEqualTo("BOC •••• 4567");
        assertThatThrownBy(() -> service.mine(26L, first.intentId())).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void requestNeedsTheMinimumNoPenaltyAndTheUsersOwnVerifiedAccount() {
        var service = service(new UnconfiguredPaymentGateway("GENIE"));
        assertThatThrownBy(() -> service.request(25L, "LKR", new BigDecimal("999.99"), 9L, "a"))
                .isInstanceOf(InvalidFieldsException.class);
        assertThatThrownBy(() -> service.request(26L, "LKR", new BigDecimal("1000"), 9L, "b"))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.request(25L, "LKR", new BigDecimal("1000"), null, "c"))
                .isInstanceOf(IllegalArgumentException.class);
        var mockBank = new PaymentInstrument(); mockBank.setMethodId(5L); mockBank.setUserId(25L); mockBank.setProvider("MOCK");
        mockBank.setType("BANK_ACCOUNT"); mockBank.setStatus("VERIFIED_MOCK");
        when(instruments.findById(5L)).thenReturn(Optional.of(mockBank));
        assertThatThrownBy(() -> service.request(25L, "LKR", new BigDecimal("1000"), 5L, "d"))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThat(service(new MockPaymentGateway()).request(25L, "LKR", new BigDecimal("1000"), 5L, "e").status()).isEqualTo("PENDING");
        when(wallets.outstandingPenalties(25L, "LKR")).thenReturn(new BigDecimal("250"));
        assertThatThrownBy(() -> service.request(25L, "LKR", new BigDecimal("1000"), 9L, "f"))
                .isInstanceOf(ConflictException.class).hasMessageContaining("penalty");
        verify(wallets, times(1)).withdrawalPosting(anyLong(), anyString(), any(), anyLong(), anyString(), any(), anyLong(), any());
    }

    @Test void markPaidSendsTheHeldMoneyOnceRecordsTheReferenceAndNotifies() {
        var service = service(new UnconfiguredPaymentGateway("GENIE"));
        var id = service.request(25L, "LKR", new BigDecimal("2000"), 9L, "w-1").intentId();
        assertThatThrownBy(() -> service.markPaid(1L, id, new MarkPaid("  "))).isInstanceOf(InvalidFieldsException.class);
        assertThatThrownBy(() -> service.markPaid(1L, id, new MarkPaid("<script>"))).isInstanceOf(InvalidFieldsException.class);
        var paid = service.markPaid(1L, id, new MarkPaid(" CEFT 88123 "));
        assertThat(paid.status()).isEqualTo("PAID");
        assertThat(paid.bankReference()).isEqualTo("CEFT 88123");
        assertThat(paid.processedByUserId()).isEqualTo(1L);
        assertThat(savedIntents.get(id).getStatus()).isEqualTo("SUCCEEDED");
        service.markPaid(1L, id, new MarkPaid("CEFT 88123"));
        verify(wallets, times(1)).withdrawalPosting(25L, "LKR", new BigDecimal("2000.00"), id, "WITHDRAW_SUCCESS", "GENIE", 1L, "CEFT 88123");
        verify(notifications, times(1)).recordAccountNotice(eq(25L), eq("CUSTOMER"), eq("WITHDRAWAL_PAID"), anyString(),
                contains("CEFT 88123"), eq("WITHDRAWAL"), eq(id));
        assertThatThrownBy(() -> service.reject(1L, id, new Reject("Wrong account number")))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("WITHDRAWAL_ALREADY_PROCESSED");
        assertThatThrownBy(() -> service.markPaid(1L, id, new MarkPaid("OTHER-REF")))
                .isInstanceOf(ConflictException.class);
    }

    @Test void rejectReturnsTheMoneyToTheWalletWithTheReason() {
        var service = service(new UnconfiguredPaymentGateway("GENIE"));
        var id = service.request(25L, "LKR", new BigDecimal("1500"), 9L, "w-2").intentId();
        assertThatThrownBy(() -> service.reject(1L, id, new Reject("no"))).isInstanceOf(InvalidFieldsException.class);
        var rejected = service.reject(1L, id, new Reject("Account name does not match"));
        assertThat(rejected.status()).isEqualTo("REJECTED");
        assertThat(rejected.rejectionReason()).isEqualTo("Account name does not match");
        assertThat(savedIntents.get(id).getStatus()).isEqualTo("FAILED");
        verify(wallets).withdrawalPosting(25L, "LKR", new BigDecimal("1500.00"), id, "WITHDRAW_RELEASE", "GENIE", 1L, null);
        verify(notifications).recordAccountNotice(eq(25L), eq("CUSTOMER"), eq("WITHDRAWAL_REJECTED"), anyString(),
                contains("back in your wallet"), eq("WITHDRAWAL"), eq(id));
        assertThatThrownBy(() -> service.markPaid(1L, id, new MarkPaid("CEFT-1")))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("WITHDRAWAL_ALREADY_PROCESSED");
    }

    @Test void providerWithdrawalIsLabelledAndTestMoneyIsFlagged() {
        when(providers.findByUserId(25L)).thenReturn(Optional.of(new com.jobhub.entity.provider.ServiceProvider()));
        when(wallets.withdrawalPosting(anyLong(), anyString(), any(), anyLong(), eq("WITHDRAW_RESERVE"), any(), anyLong(), any()))
                .thenReturn("GENIE_SANDBOX");
        var service = service(new UnconfiguredPaymentGateway("GENIE"));
        var id = service.request(25L, "LKR", new BigDecimal("1000"), 9L, "p-1").intentId();
        assertThat(savedRows.get(id).getAccountType()).isEqualTo("PROVIDER");
        when(withdrawals.findAllByStatusOrderByIntentIdAsc(eq("PROCESSING"), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(savedRows.get(id))));
        var item = service.queue(null, 0, 20).getContent().get(0);
        assertThat(item.testMoney()).isTrue();
        assertThat(item.accountType()).isEqualTo("PROVIDER");
        assertThatThrownBy(() -> service.queue("DONE", 0, 20)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void paymasterStatesBlockPayingUntilTheFileIsProcessingAndShowAsProcessingToTheOwner() {
        var service = service(new UnconfiguredPaymentGateway("GENIE"));
        long id = service.request(25L, "LKR", new BigDecimal("2000"), 9L, "pm-1").intentId();
        savedRows.get(id).setStatus("PAYMASTER_GENERATED");
        assertThat(service.mine(25L, id).status()).isEqualTo("PROCESSING");
        assertThatThrownBy(() -> service.markPaid(1L, id, new MarkPaid("REF1"))).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.reject(1L, id, new Reject("Wrong account"))).isInstanceOf(ConflictException.class);
        savedRows.get(id).setStatus("PAYMENT_PROCESSING");
        assertThat(service.markPaid(1L, id, new MarkPaid("REF1")).status()).isEqualTo("PAID");
    }
}

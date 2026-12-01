package com.jobhub.service.finance;

import com.jobhub.dto.customer.BankAccountApi.Register;
import com.jobhub.dto.customer.BankAccountApi.Reject;
import com.jobhub.entity.auth.User;
import com.jobhub.entity.finance.Bank;
import com.jobhub.entity.finance.BankAccountDetail;
import com.jobhub.entity.finance.BankBranch;
import com.jobhub.entity.finance.PaymentInstrument;
import com.jobhub.entity.market.Market;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.MockPaymentGateway;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.finance.*;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.service.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BankAccountServiceTest {
    static final long USER = 25L, ADMIN = 1L;
    @Mock PaymentInstrumentRepository instruments;
    @Mock BankAccountDetailRepository details;
    @Mock BankRepository banks;
    @Mock BankBranchRepository branches;
    @Mock MarketRepository markets;
    @Mock UserRepository users;
    @Mock GatewayIntentRepository intents;
    @Mock AuditService audit;
    BankAccountCipher cipher = new BankAccountCipher("", Base64.getEncoder().encodeToString(new byte[32]));
    BankAccountService service;
    Map<Long, PaymentInstrument> savedMethods = new HashMap<>();
    Map<Long, BankAccountDetail> savedDetails = new HashMap<>();
    Bank commercial;
    BankBranch kollupitiya;

    @BeforeEach
    void setUp() {
        service = new BankAccountService(instruments, details, banks, branches, markets, users, intents, cipher,
                new MockPaymentGateway(), audit);
        Market lk = new Market(); lk.setMarketId(1L); lk.setCountryCode("LK"); lk.setDefaultCurrency("LKR"); lk.setStatus("ACTIVE");
        when(markets.findById(1L)).thenReturn(Optional.of(lk));
        commercial = bank(3L, "7056", "Commercial Bank of Ceylon", "ACTIVE");
        commercial.setAccountNumberMinLength(10); commercial.setAccountNumberMaxLength(10);
        when(banks.findById(3L)).thenReturn(Optional.of(commercial));
        when(banks.findAllById(any())).thenReturn(List.of(commercial));
        kollupitiya = new BankBranch(); kollupitiya.setBranchId(40L); kollupitiya.setBankId(3L); kollupitiya.setCode("012");
        kollupitiya.setName("Kollupitiya"); kollupitiya.setCity("Colombo 03"); kollupitiya.setStatus("ACTIVE");
        when(branches.findById(40L)).thenReturn(Optional.of(kollupitiya));
        when(branches.findAllById(any())).thenReturn(List.of(kollupitiya));
        User user = new User(); user.setStatus("ACTIVE");
        when(users.lockById(anyLong())).thenReturn(Optional.of(user));
        when(instruments.save(any())).thenAnswer(i -> {
            PaymentInstrument m = i.getArgument(0);
            if (m.getMethodId() == null) m.setMethodId(90L + savedMethods.size());
            savedMethods.put(m.getMethodId(), m);
            return m;
        });
        when(instruments.findById(anyLong())).thenAnswer(i -> Optional.ofNullable(savedMethods.get((Long) i.getArgument(0))));
        when(details.save(any())).thenAnswer(i -> { BankAccountDetail d = i.getArgument(0); savedDetails.put(d.getMethodId(), d); return d; });
        when(details.findById(anyLong())).thenAnswer(i -> Optional.ofNullable(savedDetails.get((Long) i.getArgument(0))));
        when(details.findAllByMethodIdIn(any())).thenAnswer(i -> {
            Collection<Long> ids = i.getArgument(0);
            return ids.stream().map(savedDetails::get).filter(Objects::nonNull).toList();
        });
    }

    @Test
    void registersPendingAccountWithEncryptedNumberAndMaskedSummary() {
        var method = service.register(USER, new Register(1L, "  Madu   Perera ", 3L, 40L, "8001 234-567"));

        assertThat(method.type()).isEqualTo("BANK_ACCOUNT");
        assertThat(method.status()).isEqualTo("PENDING_VERIFICATION");
        assertThat(method.usableForWithdrawals()).isFalse();
        assertThat(method.displayLabel()).isEqualTo("Commercial Bank of Ceylon •••• 4567");
        var summary = method.bankAccount();
        assertThat(summary.bankName()).isEqualTo("Commercial Bank of Ceylon");
        assertThat(summary.branchName()).isEqualTo("Kollupitiya");
        assertThat(summary.accountHolderName()).isEqualTo("Madu Perera");
        assertThat(summary.maskedAccountNumber()).isEqualTo("•••• 4567");
        assertThat(summary.verificationStatus()).isEqualTo("PENDING_VERIFICATION");
        assertThat(summary.currencyCode()).isEqualTo("LKR");
        assertThat(method.toString()).doesNotContain("8001234567");

        var stored = savedDetails.get(method.methodId());
        assertThat(stored.getAccountNumberCiphertext()).startsWith("v1:").doesNotContain("8001234567");
        assertThat(cipher.decrypt(USER, stored.getAccountNumberCiphertext())).isEqualTo("8001234567");
        assertThatThrownBy(() -> cipher.decrypt(26L, stored.getAccountNumberCiphertext())).isInstanceOf(IllegalStateException.class);
        assertThat(stored.getAccountNumberFingerprint()).isEqualTo(cipher.fingerprint("LK", "7056", "8001234567"));

        var auditValue = ArgumentCaptor.forClass(Object.class);
        verify(audit).record(eq(USER), eq("BANK_ACCOUNT_SUBMITTED"), eq("PAYMENT_INSTRUMENT"), eq(method.methodId()), isNull(), auditValue.capture());
        assertThat(auditValue.getValue().toString()).doesNotContain("8001234567").contains("4567");
    }

    @Test
    void reportsEveryInvalidFieldWithoutEchoingTheNumber() {
        var error = catchThrowableOfType(() -> service.register(USER, new Register(1L, "M4du", 3L, null, "12AB-999")),
                InvalidFieldsException.class);
        assertThat(error.getCode()).isEqualTo("BANK_ACCOUNT_INVALID");
        assertThat(error.getErrors()).containsOnlyKeys("accountHolderName", "branchId", "accountNumber");
        assertThat(error.getErrors().get("accountNumber")).isEqualTo("Account number must contain digits only")
                .doesNotContain("12AB");

        var length = catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu", 3L, 40L, "123")),
                InvalidFieldsException.class);
        assertThat(length.getErrors().get("accountNumber")).isEqualTo("Account number must be 10-10 digits for Commercial Bank of Ceylon");

        BankBranch otherBank = new BankBranch(); otherBank.setBranchId(41L); otherBank.setBankId(9L); otherBank.setStatus("ACTIVE");
        when(branches.findById(41L)).thenReturn(Optional.of(otherBank));
        assertThat(catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu", 3L, 41L, "8001234567")),
                InvalidFieldsException.class).getErrors()).containsOnlyKeys("branchId");

        assertThat(catchThrowableOfType(() -> service.register(USER, new Register(null, "", null, null, "")),
                InvalidFieldsException.class).getErrors()).containsOnlyKeys("marketId", "bankId", "accountHolderName", "accountNumber");
        verifyNoInteractions(details);
    }

    @Test
    void disabledOrForeignBankIsNotSupported() {
        commercial.setStatus("DISABLED");
        var error = catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu", 3L, 40L, "8001234567")),
                InvalidFieldsException.class);
        assertThat(error.getCode()).isEqualTo("BANK_NOT_SUPPORTED");
        assertThat(error.getErrors()).containsOnlyKeys("bankId");
        commercial.setStatus("ACTIVE"); commercial.setCountryCode("IN");
        assertThat(catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu", 3L, 40L, "8001234567")),
                InvalidFieldsException.class).getCode()).isEqualTo("BANK_NOT_SUPPORTED");
    }

    @Test
    void oneAccountPerUserDuplicatesAreBlockedAndRejectedAccountIsReplacedInPlace() {
        var first = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567"));
        when(instruments.findByUserIdAndProviderAndType(USER, "BANK_TRANSFER", "BANK_ACCOUNT"))
                .thenAnswer(i -> Optional.ofNullable(savedMethods.get(first.methodId())));
        assertThatThrownBy(() -> service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234999")))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BANK_ACCOUNT_ALREADY_EXISTS");

        when(details.existsForOtherUser(eq(cipher.fingerprint("LK", "7056", "8001234567")), eq(26L), any())).thenReturn(true);
        assertThatThrownBy(() -> service.register(26L, new Register(1L, "Someone Else", 3L, 40L, "8001234567")))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BANK_ACCOUNT_DUPLICATE");

        service.reject(ADMIN, first.methodId(), new Reject("Name does not match the bank book"));
        var again = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234999"));
        assertThat(again.methodId()).isEqualTo(first.methodId());
        assertThat(again.status()).isEqualTo("PENDING_VERIFICATION");
        assertThat(again.bankAccount().rejectionReason()).isNull();
        assertThat(again.bankAccount().maskedAccountNumber()).isEqualTo("•••• 4999");
    }

    @Test
    void financeReviewVerifiesOrRejectsOnlyPendingAccountsAndAuditsFullNumberReads() {
        var method = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567"));
        when(details.findAllByAccountNumberFingerprint(any())).thenReturn(List.of(savedDetails.get(method.methodId())));

        var detail = service.detail(ADMIN, method.methodId());
        assertThat(detail.accountNumber()).isEqualTo("8001234567");
        assertThat(detail.otherRegistrations()).isEmpty();
        verify(audit).record(eq(ADMIN), eq("BANK_ACCOUNT_VIEWED"), any(), eq(method.methodId()), any(), any());

        assertThatThrownBy(() -> service.reject(ADMIN, method.methodId(), new Reject("no")))
                .isInstanceOf(InvalidFieldsException.class);
        var verified = service.verify(ADMIN, method.methodId());
        assertThat(verified.status()).isEqualTo("VERIFIED");
        assertThat(verified.bankAccount().reviewedAt()).isNotNull();
        assertThat(service.methods(List.of(savedMethods.get(method.methodId()))).get(0).usableForWithdrawals()).isTrue();
        assertThatThrownBy(() -> service.verify(ADMIN, method.methodId()))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BANK_ACCOUNT_NOT_PENDING");

        when(intents.existsByMethodIdAndStatus(method.methodId(), "PENDING")).thenReturn(true);
        assertThatThrownBy(() -> service.reject(ADMIN, method.methodId(), new Reject("Account closed by the bank")))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("PAYMENT_METHOD_IN_USE");
        when(intents.existsByMethodIdAndStatus(method.methodId(), "PENDING")).thenReturn(false);
        var rejected = service.reject(ADMIN, method.methodId(), new Reject("Account closed by the bank"));
        assertThat(rejected.bankAccount().verificationStatus()).isEqualTo("REJECTED");
        assertThat(rejected.bankAccount().rejectionReason()).isEqualTo("Account closed by the bank");
    }

    @Test
    void withdrawalNeedsVerifiedAccountInTheSameCurrency() {
        var method = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567"));
        var row = savedMethods.get(method.methodId());
        assertThatThrownBy(() -> service.requireWithdrawable(row, "LKR"))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BANK_ACCOUNT_NOT_VERIFIED");
        service.verify(ADMIN, method.methodId());
        service.requireWithdrawable(row, "LKR");
        assertThatThrownBy(() -> service.requireWithdrawable(row, "USD"))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BANK_ACCOUNT_CURRENCY_MISMATCH");
    }

    @Test
    void formOffersOnlyActiveBanksThatCanBeCompleted() {
        Bank noBranches = bank(4L, "7278", "Sampath Bank", "ACTIVE");
        Bank noBranchNeeded = bank(5L, "7719", "National Savings Bank", "ACTIVE");
        noBranchNeeded.setBranchRequired(false);
        when(banks.findAllByCountryCodeAndStatusOrderByDisplayOrderAscNameAsc("LK", "ACTIVE"))
                .thenReturn(List.of(commercial, noBranches, noBranchNeeded));
        when(branches.countActiveByBank(List.of(3L, 4L, 5L))).thenReturn(List.<Object[]>of(new Object[]{3L, 12L}));

        var form = service.form(1L);

        assertThat(form.countryCode()).isEqualTo("LK");
        assertThat(form.currencyCode()).isEqualTo("LKR");
        assertThat(form.banks()).extracting(b -> b.code()).containsExactly("7056", "7719");
        assertThat(form.fields()).extracting(f -> f.field()).containsExactly("accountHolderName", "bankId", "branchId", "accountNumber");
        assertThatThrownBy(() -> service.form(2L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void branchSearchMatchesNameCityOrCodePrefix() {
        BankBranch galle = new BankBranch(); galle.setBranchId(41L); galle.setBankId(3L); galle.setCode("101");
        galle.setName("Galle Fort"); galle.setCity("Galle"); galle.setStatus("ACTIVE");
        when(branches.findAllByBankIdAndStatusOrderByNameAscCodeAsc(3L, "ACTIVE")).thenReturn(List.of(galle, kollupitiya));
        assertThat(service.branches(3L, "colombo")).extracting(b -> b.code()).containsExactly("012");
        assertThat(service.branches(3L, "10")).extracting(b -> b.code()).containsExactly("101");
        assertThat(service.branches(3L, null)).hasSize(2);
        commercial.setStatus("DISABLED");
        assertThatThrownBy(() -> service.branches(3L, null)).isInstanceOf(ResourceNotFoundException.class);
    }

    private static Bank bank(Long id, String code, String name, String status) {
        Bank bank = new Bank();
        bank.setBankId(id); bank.setCountryCode("LK"); bank.setCode(code); bank.setName(name); bank.setStatus(status);
        bank.setBranchRequired(true); bank.setAccountNumberMinLength(6); bank.setAccountNumberMaxLength(20);
        return bank;
    }
}

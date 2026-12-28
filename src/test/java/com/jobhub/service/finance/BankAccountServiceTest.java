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
    @Mock com.jobhub.service.upload.S3PrivateDocumentService documents;
    BankAccountCipher cipher = new BankAccountCipher("", Base64.getEncoder().encodeToString(new byte[32]));
    BankAccountService service;
    Map<Long, PaymentInstrument> savedMethods = new HashMap<>();
    Map<Long, BankAccountDetail> savedDetails = new HashMap<>();
    Bank commercial;
    BankBranch kollupitiya;

    static String proof(long userId) { return "customers/" + userId + "/documents/passbook-1.jpg"; }

    @BeforeEach
    void setUp() {
        service = new BankAccountService(instruments, details, banks, branches, markets, users, intents, cipher,
                audit, documents);
        when(documents.inspectCustomerFile(anyLong(), anyString()))
                .thenReturn(new com.jobhub.service.upload.S3PrivateDocumentService.CustomerFile("image/jpeg", 2048L));
        when(documents.adminViewUrl(anyString())).thenAnswer(i -> new com.jobhub.dto.upload.PresignedUrlResponse(
                i.getArgument(0), "https://signed.example/proof", java.time.Instant.parse("2026-12-08T10:10:00Z")));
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
        var method = service.register(USER, new Register(1L, "  Madu   Perera ", 3L, 40L, "8001 234-567", proof(USER)));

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
    void unlistedBankCanBeTypedWithOptionalBranchAndSwift() {
        var method = service.register(USER, new Register(1L, "Madu Perera", null, null, "GB29 NWBK 6016 1331 9268 19",
                proof(USER), "  Nations   Trust Bank ", "Colombo Main", "nwbkgb2l"));

        assertThat(method.status()).isEqualTo("PENDING_VERIFICATION");
        assertThat(method.displayLabel()).isEqualTo("Nations Trust Bank •••• 6819");
        var summary = method.bankAccount();
        assertThat(summary.manualEntry()).isTrue();
        assertThat(summary.bankId()).isNull();
        assertThat(summary.bankName()).isEqualTo("Nations Trust Bank");
        assertThat(summary.branchName()).isEqualTo("Colombo Main");
        assertThat(summary.swiftCode()).isEqualTo("NWBKGB2L");
        var stored = savedDetails.get(method.methodId());
        assertThat(stored.getBankId()).isNull();
        assertThat(cipher.decrypt(USER, stored.getAccountNumberCiphertext())).isEqualTo("GB29NWBK60161331926819");
        assertThat(stored.getAccountNumberFingerprint()).isEqualTo(cipher.fingerprint("LK", "SWIFT:NWBKGB", "GB29NWBK60161331926819"));
    }

    @Test
    void typedBankIsValidatedAndCannotBeMixedWithBankId() {
        var none = catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu", null, null, "8001234567", proof(USER))),
                InvalidFieldsException.class);
        assertThat(none.getErrors()).containsOnlyKeys("bankId");
        var bad = catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu", null, 40L, "12", proof(USER),
                "X", null, "BAD")), InvalidFieldsException.class);
        assertThat(bad.getErrors()).containsOnlyKeys("bankName", "swiftCode", "branchId", "accountNumber");
        var both = catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu", 3L, 40L, "8001234567", proof(USER),
                "Other Bank", null, null)), InvalidFieldsException.class);
        assertThat(both.getErrors()).containsKey("bankName");
    }

    @Test
    void reportsEveryInvalidFieldWithoutEchoingTheNumber() {
        var error = catchThrowableOfType(() -> service.register(USER, new Register(1L, "M4du", 3L, null, "12AB-999", proof(USER))),
                InvalidFieldsException.class);
        assertThat(error.getCode()).isEqualTo("BANK_ACCOUNT_INVALID");
        assertThat(error.getErrors()).containsOnlyKeys("accountHolderName", "branchId", "accountNumber");
        assertThat(error.getErrors().get("accountNumber")).isEqualTo("Account number must contain digits only")
                .doesNotContain("12AB");

        var length = catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu", 3L, 40L, "123", proof(USER))),
                InvalidFieldsException.class);
        assertThat(length.getErrors().get("accountNumber")).isEqualTo("Account number must be 10-10 digits for Commercial Bank of Ceylon");

        BankBranch otherBank = new BankBranch(); otherBank.setBranchId(41L); otherBank.setBankId(9L); otherBank.setStatus("ACTIVE");
        when(branches.findById(41L)).thenReturn(Optional.of(otherBank));
        assertThat(catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu", 3L, 41L, "8001234567", proof(USER))),
                InvalidFieldsException.class).getErrors()).containsOnlyKeys("branchId");

        assertThat(catchThrowableOfType(() -> service.register(USER, new Register(null, "", null, null, "", proof(USER))),
                InvalidFieldsException.class).getErrors()).containsOnlyKeys("marketId", "bankId", "accountHolderName", "accountNumber");
        verifyNoInteractions(details);
    }

    @Test
    void disabledOrForeignBankIsNotSupported() {
        commercial.setStatus("DISABLED");
        var error = catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu", 3L, 40L, "8001234567", proof(USER))),
                InvalidFieldsException.class);
        assertThat(error.getCode()).isEqualTo("BANK_NOT_SUPPORTED");
        assertThat(error.getErrors()).containsOnlyKeys("bankId");
        commercial.setStatus("ACTIVE"); commercial.setCountryCode("IN");
        assertThat(catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu", 3L, 40L, "8001234567", proof(USER))),
                InvalidFieldsException.class).getCode()).isEqualTo("BANK_NOT_SUPPORTED");
    }

    @Test
    void oneAccountPerUserDuplicatesAreBlockedAndRejectedAccountIsReplacedInPlace() {
        var first = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", proof(USER)));
        when(instruments.findByUserIdAndProviderAndType(USER, "BANK_TRANSFER", "BANK_ACCOUNT"))
                .thenAnswer(i -> Optional.ofNullable(savedMethods.get(first.methodId())));
        assertThatThrownBy(() -> service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234999", proof(USER))))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BANK_ACCOUNT_ALREADY_EXISTS");

        when(details.existsForOtherUser(eq(cipher.fingerprint("LK", "7056", "8001234567")), eq(26L), any())).thenReturn(true);
        assertThatThrownBy(() -> service.register(26L, new Register(1L, "Someone Else", 3L, 40L, "8001234567", proof(26L))))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BANK_ACCOUNT_DUPLICATE");

        service.reject(ADMIN, first.methodId(), new Reject("Name does not match the bank book"));
        var again = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234999", proof(USER)));
        assertThat(again.methodId()).isEqualTo(first.methodId());
        assertThat(again.status()).isEqualTo("PENDING_VERIFICATION");
        assertThat(again.bankAccount().rejectionReason()).isNull();
        assertThat(again.bankAccount().maskedAccountNumber()).isEqualTo("•••• 4999");
    }

    @Test
    void financeReviewVerifiesOrRejectsOnlyPendingAccountsAndAuditsFullNumberReads() {
        var method = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", proof(USER)));
        when(details.findAllByAccountNumberFingerprint(any())).thenReturn(List.of(savedDetails.get(method.methodId())));

        var detail = service.detail(ADMIN, method.methodId());
        assertThat(detail.accountNumber()).isEqualTo("8001234567");
        assertThat(detail.otherRegistrations()).isEmpty();
        assertThat(detail.proof().contentType()).isEqualTo("image/jpeg");
        assertThat(detail.proof().url()).isEqualTo("https://signed.example/proof");
        assertThat(detail.bankAccount().proofUploaded()).isTrue();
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
    void proofMustBeTheUsersOwnPdfOrImageAndIsNeededToVerify() {
        var missing = catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", null)),
                InvalidFieldsException.class);
        assertThat(missing.getErrors()).containsOnlyKeys("proofDocumentKey");
        assertThat(catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", proof(26L))),
                InvalidFieldsException.class).getErrors()).containsOnlyKeys("proofDocumentKey");
        when(documents.inspectCustomerFile(USER, "customers/25/documents/statement.pdf"))
                .thenReturn(new com.jobhub.service.upload.S3PrivateDocumentService.CustomerFile("text/plain", 10L));
        assertThat(catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567",
                "customers/25/documents/statement.pdf")), InvalidFieldsException.class).getErrors()).containsOnlyKeys("proofDocumentKey");
        when(documents.inspectProviderFile(USER, "providers/25/documents/gone.png"))
                .thenThrow(new IllegalArgumentException("Uploaded file does not exist"));
        assertThat(catchThrowableOfType(() -> service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567",
                "providers/25/documents/gone.png")), InvalidFieldsException.class).getErrors().get("proofDocumentKey"))
                .contains("not found");
        verify(instruments, never()).save(any());

        var method = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", proof(USER)));
        assertThat(savedDetails.get(method.methodId()).getProofDocumentKey()).isEqualTo(proof(USER));
        savedDetails.get(method.methodId()).setProofDocumentKey(null); // an account added before proof was required
        assertThatThrownBy(() -> service.verify(ADMIN, method.methodId()))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BANK_ACCOUNT_PROOF_MISSING");
        assertThat(service.detail(ADMIN, method.methodId()).proof()).isNull();
    }

    @Test
    void withdrawalNeedsVerifiedAccountInTheSameCurrency() {
        var method = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", proof(USER)));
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
        assertThat(form.fields()).extracting(f -> f.field()).containsExactly("accountHolderName", "bankId", "bankName", "branchName",
                "swiftCode", "branchId", "accountNumber", "proofDocumentKey");
        assertThat(form.manualEntryAllowed()).isTrue();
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

    /** Repository stand-in: other users' registrations with this fingerprint in the given statuses. */
    void fakeDuplicateQueries() {
        when(details.existsForOtherUser(anyString(), anyLong(), any())).thenAnswer(i -> savedDetails.values().stream()
                .anyMatch(d -> d.getAccountNumberFingerprint().equals(i.getArgument(0))
                        && !savedMethods.get(d.getMethodId()).getUserId().equals(i.getArgument(1))
                        && ((Collection<?>) i.getArgument(2)).contains(savedMethods.get(d.getMethodId()).getStatus())));
        when(details.findAllByAccountNumberFingerprint(anyString())).thenAnswer(i -> savedDetails.values().stream()
                .filter(d -> d.getAccountNumberFingerprint().equals(i.getArgument(0))).toList());
        when(instruments.findAllByMethodIdIn(any())).thenAnswer(i -> ((Collection<Long>) i.getArgument(0)).stream()
                .map(savedMethods::get).filter(Objects::nonNull).toList());
    }

    @Test
    void pendingRegistrationDoesNotLockOutTheRealOwnerAndVerifyingOneRejectsTheOthers() {
        fakeDuplicateQueries();
        var wrong = service.register(26L, new Register(1L, "Wrong Person", 3L, 40L, "8001234567", proof(26L)));
        var owner = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", proof(USER)));
        assertThat(owner.status()).isEqualTo("PENDING_VERIFICATION");

        service.verify(ADMIN, owner.methodId());
        assertThat(savedMethods.get(owner.methodId()).getStatus()).isEqualTo("VERIFIED");
        assertThat(savedMethods.get(wrong.methodId()).getStatus()).isEqualTo("REJECTED");
        assertThat(savedDetails.get(wrong.methodId()).getRejectionReason()).isEqualTo(BankAccountService.VERIFIED_ELSEWHERE);

        // Once verified, a third user is blocked with the same message as before.
        assertThatThrownBy(() -> service.register(27L, new Register(1L, "Third Person", 3L, 40L, "8001234567", proof(27L))))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BANK_ACCOUNT_DUPLICATE");
    }

    @Test
    void verifyIsRefusedWhenAnotherUserIsAlreadyVerified() {
        fakeDuplicateQueries();
        var first = service.register(26L, new Register(1L, "First Person", 3L, 40L, "8001234567", proof(26L)));
        var second = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", proof(USER)));
        savedMethods.get(first.methodId()).setStatus("VERIFIED");
        assertThatThrownBy(() -> service.verify(ADMIN, second.methodId()))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BANK_ACCOUNT_DUPLICATE");
    }

    @Test
    void pendingAccountCanBeEditedIncludingTheNumberButNotOnceVerified() {
        fakeDuplicateQueries();
        var first = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", proof(USER)));
        when(instruments.findByUserIdAndProviderAndType(USER, "BANK_TRANSFER", "BANK_ACCOUNT"))
                .thenAnswer(i -> Optional.ofNullable(savedMethods.get(first.methodId())));
        var edited = service.update(USER, first.methodId(), new Register(1L, "Madu Perera", 3L, 40L, "8001239999", proof(USER)));
        assertThat(edited.methodId()).isEqualTo(first.methodId());
        assertThat(edited.status()).isEqualTo("PENDING_VERIFICATION");
        assertThat(edited.displayLabel()).endsWith("9999");
        assertThat(savedDetails.get(first.methodId()).getAccountNumberFingerprint()).isEqualTo(cipher.fingerprint("LK", "7056", "8001239999"));
        verify(audit).record(eq(USER), eq("BANK_ACCOUNT_EDITED"), any(), eq(first.methodId()), any(), any());

        assertThatThrownBy(() -> service.update(USER, 999L, new Register(1L, "Madu Perera", 3L, 40L, "8001239999", proof(USER))))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.update(26L, first.methodId(), new Register(1L, "Madu Perera", 3L, 40L, "8001239999", proof(26L))))
                .isInstanceOf(ResourceNotFoundException.class);

        service.verify(ADMIN, first.methodId());
        assertThatThrownBy(() -> service.update(USER, first.methodId(), new Register(1L, "Madu Perera", 3L, 40L, "8001230000", proof(USER))))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("BANK_ACCOUNT_NOT_EDITABLE");
    }

    @Test
    void ownerCanPreviewTheirProofButNobodyElseCan() {
        fakeDuplicateQueries();
        var first = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", proof(USER)));
        when(instruments.findById(first.methodId())).thenAnswer(i -> Optional.ofNullable(savedMethods.get(first.methodId())));
        var proof = service.ownerProof(USER, first.methodId());
        assertThat(proof.url()).isNotBlank();
        assertThat(proof.contentType()).isEqualTo("image/jpeg");
        assertThatThrownBy(() -> service.ownerProof(26L, first.methodId()))
                .isInstanceOf(ResourceNotFoundException.class).extracting("code").isEqualTo("BANK_ACCOUNT_PROOF_NOT_FOUND");
        savedDetails.get(first.methodId()).setProofDocumentKey(null);
        assertThatThrownBy(() -> service.ownerProof(USER, first.methodId()))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void editWithoutAProofKeepsTheStoredProofAndANewKeyReplacesIt() {
        fakeDuplicateQueries();
        String original = proof(USER);
        var first = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", original));
        when(instruments.findByUserIdAndProviderAndType(USER, "BANK_TRANSFER", "BANK_ACCOUNT"))
                .thenAnswer(i -> Optional.ofNullable(savedMethods.get(first.methodId())));
        String storedKey = savedDetails.get(first.methodId()).getProofDocumentKey();

        service.update(USER, first.methodId(), new Register(1L, "Madu Perera", 3L, 40L, "8001239999", null));
        assertThat(savedDetails.get(first.methodId()).getProofDocumentKey()).isEqualTo(storedKey);
        service.update(USER, first.methodId(), new Register(1L, "Madu Perera", 3L, 40L, "8001239999", "  "));
        assertThat(savedDetails.get(first.methodId()).getProofDocumentKey()).isEqualTo(storedKey);

        // A sent key is still validated: someone else's upload is refused and the stored proof is untouched.
        assertThatThrownBy(() -> service.update(USER, first.methodId(),
                new Register(1L, "Madu Perera", 3L, 40L, "8001239999", proof(26L))))
                .isInstanceOf(InvalidFieldsException.class).extracting("errors").asString().contains("proofDocumentKey");
        assertThat(savedDetails.get(first.methodId()).getProofDocumentKey()).isEqualTo(storedKey);

        // With no stored proof and none sent, the edit is refused on the proof field.
        savedDetails.get(first.methodId()).setProofDocumentKey(null);
        assertThatThrownBy(() -> service.update(USER, first.methodId(),
                new Register(1L, "Madu Perera", 3L, 40L, "8001239999", null)))
                .isInstanceOf(InvalidFieldsException.class)
                .satisfies(e -> {
                    assertThat(((InvalidFieldsException) e).getCode()).isEqualTo("BANK_ACCOUNT_INVALID");
                    assertThat(((InvalidFieldsException) e).getErrors()).containsKey("proofDocumentKey");
                });
        // Adding (not editing) still requires a proof.
        assertThatThrownBy(() -> service.register(27L, new Register(1L, "Other Person", 3L, 40L, "8001231111", null)))
                .isInstanceOf(InvalidFieldsException.class);
    }

    @Test
    void adminSearchFindsEveryRegistrationOfOneNumberAndIsAudited() {
        fakeDuplicateQueries();
        var a = service.register(26L, new Register(1L, "Wrong Person", 3L, 40L, "8001234567", proof(26L)));
        var b = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001234567", proof(USER)));
        service.register(27L, new Register(1L, "Other Account", 3L, 40L, "8001230000", proof(27L)));
        var found = service.search(ADMIN, 1L, 3L, null, null, "8001 234-567");
        assertThat(found).extracting(x -> x.methodId()).containsExactly(a.methodId(), b.methodId());
        assertThat(found).extracting(x -> x.userId()).containsExactly(26L, USER);
        verify(audit).record(eq(ADMIN), eq("BANK_ACCOUNT_SEARCHED"), any(), isNull(), isNull(), any());
        assertThatThrownBy(() -> service.search(ADMIN, 1L, null, null, null, "8001234567")).isInstanceOf(InvalidFieldsException.class);
    }

    @Test
    void ownerReadsIncludeTheFullNumberButOtherReadsStayMasked() {
        var m = service.register(USER, new Register(1L, "Madu Perera", 3L, 40L, "8001 234-567", proof(USER)));
        var row = savedMethods.get(m.methodId());
        var own = service.ownerMethods(USER, List.of(row)).get(0).bankAccount();
        assertThat(own.accountNumber()).isEqualTo("8001234567");
        assertThat(own.maskedAccountNumber()).isEqualTo("•••• 4567");
        assertThat(service.methods(List.of(row)).get(0).bankAccount().accountNumber()).isNull();
        assertThat(service.ownerMethods(26L, List.of(row)).get(0).bankAccount().accountNumber()).isNull();
        assertThat(m.bankAccount().accountNumber()).isNull();
    }
}

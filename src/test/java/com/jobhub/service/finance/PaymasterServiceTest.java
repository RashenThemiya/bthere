package com.jobhub.service.finance;

import com.jobhub.dto.customer.PaymasterApi.*;
import com.jobhub.dto.customer.WithdrawalsApi.MarkPaid;
import com.jobhub.entity.finance.*;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.repository.finance.*;
import com.jobhub.service.audit.AuditService;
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
class PaymasterServiceTest {
    @Mock WalletWithdrawalRepository withdrawals;
    @Mock GatewayIntentRepository intents;
    @Mock PaymentInstrumentRepository instruments;
    @Mock BankAccountDetailRepository details;
    @Mock BankRepository banks;
    @Mock BankBranchRepository branches;
    @Mock BankAccountCipher cipher;
    @Mock PaymasterExportRepository exports;
    @Mock PaymasterExportFileRepository files;
    @Mock PaymasterExportItemRepository items;
    @Mock PaymasterFileStorage storage;
    @Mock WithdrawalService withdrawalService;
    @Mock AuditService audit;

    final Map<Long, WalletWithdrawal> rows = new TreeMap<>();
    final Map<Long, GatewayIntent> intentRows = new HashMap<>();
    final Map<Long, PaymentInstrument> methods = new HashMap<>();
    final Map<Long, BankAccountDetail> detailRows = new HashMap<>();
    final Map<Long, PaymasterExportFile> fileRows = new HashMap<>();
    final Map<String, byte[]> stored = new HashMap<>();
    final List<PaymasterExportItem> itemRows = new ArrayList<>();
    PaymasterService service;

    @BeforeEach void setup() {
        service = new PaymasterService(withdrawals, intents, instruments, details, banks, branches, cipher, exports,
                files, items, storage, withdrawalService, audit, new BigDecimal("10000000.00"), "BTHERE PAYOUT",
                "BTHERE WITHDRAWAL", "784001", "CONSULTANCY FEES LEGAL CHARGES AND SALARIES", "COMBANK", "CCEYLK",
                "BTHERE Payout", false);
        var combank = bank(1L, "COMBANK", "Commercial Bank", "CCEYLKLX");
        var boc = bank(2L, "BOC", "Bank of Ceylon", "BCEYLKLX");
        var branch = new BankBranch(); branch.setBranchId(20L); branch.setBankId(2L); branch.setCode("001");
        branch.setName("City"); branch.setStatus("ACTIVE"); branch.setSwiftCode("BCEYLKLX001");
        lenient().when(banks.findAllById(any())).thenReturn(List.of(combank, boc));
        lenient().when(branches.findAllById(any())).thenReturn(List.of(branch));
        lenient().when(withdrawals.findAllById(any())).thenAnswer(i -> pick(rows, i.getArgument(0)));
        lenient().when(withdrawals.lockAllById(any())).thenAnswer(i -> pick(rows, i.getArgument(0)));
        lenient().when(withdrawals.findAllByPaymasterFileIdOrderByIntentIdAsc(anyLong())).thenAnswer(i ->
                rows.values().stream().filter(w -> i.getArgument(0).equals(w.getPaymasterFileId())).toList());
        lenient().when(withdrawals.findAllByPaymasterFileIdIn(any())).thenAnswer(i ->
                rows.values().stream().filter(w -> ((Collection<?>) i.getArgument(0)).contains(w.getPaymasterFileId())).toList());
        lenient().when(intents.findAllById(any())).thenAnswer(i -> pick(intentRows, i.getArgument(0)));
        lenient().when(instruments.findAllByMethodIdIn(any())).thenAnswer(i -> pick(methods, i.getArgument(0)));
        lenient().when(details.findAllById(any())).thenAnswer(i -> pick(detailRows, i.getArgument(0)));
        lenient().when(cipher.decrypt(anyLong(), anyString())).thenAnswer(i -> ((String) i.getArgument(1)).substring(3));
        lenient().when(exports.save(any())).thenAnswer(i -> { PaymasterExport e = i.getArgument(0); e.setExportId(7L); return e; });
        lenient().when(files.save(any())).thenAnswer(i -> {
            PaymasterExportFile f = i.getArgument(0);
            if (f.getFileId() == null) f.setFileId(100L + fileRows.size());
            fileRows.put(f.getFileId(), f); return f;
        });
        lenient().when(files.lockById(anyLong())).thenAnswer(i -> Optional.ofNullable(fileRows.get(i.getArgument(0))));
        lenient().when(items.saveAll(any())).thenAnswer(i -> { ((Iterable<PaymasterExportItem>) i.getArgument(0)).forEach(itemRows::add); return List.of(); });
        lenient().when(storage.put(anyLong(), anyString(), any())).thenAnswer(i -> {
            String key = "k" + stored.size(); stored.put(key, i.getArgument(2)); return key;
        });
        lenient().when(storage.get(anyString())).thenAnswer(i -> stored.get(i.getArgument(0)));
    }

    static Bank bank(Long id, String code, String name, String swift) {
        var b = new Bank(); b.setBankId(id); b.setCountryCode("LK"); b.setCode(code); b.setName(name);
        b.setSwiftCode(swift); b.setStatus("ACTIVE"); return b;
    }

    @SuppressWarnings("unchecked")
    static <T> List<T> pick(Map<Long, T> map, Object ids) {
        List<T> out = new ArrayList<>();
        ((Iterable<Long>) ids).forEach(id -> { if (map.containsKey(id)) out.add(map.get(id)); });
        return out;
    }

    /** A PROCESSING real-money LKR withdrawal to a bank account (bankId null = typed bank). */
    BankAccountDetail withdrawal(long id, String amount, Long bankId, Long branchId, String account) {
        var w = new WalletWithdrawal(); w.setIntentId(id); w.setUserId(id + 1000); w.setStatus("PROCESSING");
        w.setFundingMode("GENIE"); w.setAccountType("PROVIDER");
        rows.put(id, w);
        var intent = new GatewayIntent(); intent.setIntentId(id); intent.setCurrencyCode("LKR");
        intent.setAmount(new BigDecimal(amount).setScale(4)); intent.setMethodId(id + 500);
        intentRows.put(id, intent);
        var m = new PaymentInstrument(); m.setMethodId(id + 500); m.setProvider(BankAccountService.PROVIDER);
        methods.put(id + 500, m);
        var d = new BankAccountDetail(); d.setMethodId(id + 500); d.setCountryCode("LK"); d.setBankId(bankId);
        d.setBranchId(branchId); d.setAccountHolderName("K Perera"); d.setAccountNumberCiphertext("ct-" + account);
        d.setAccountNumberLast4(account.substring(account.length() - 4));
        detailRows.put(id + 500, d);
        return d;
    }

    @Test void previewDecidesIntrabankOrDomesticAndPlansFiles() {
        withdrawal(1, "2500.00", 1L, null, "8220021514");
        withdrawal(2, "1000.50", 2L, 20L, "100153706409");
        var p = service.preview(new Selection(List.of(2L, 1L, 2L)));
        assertThat(p.valid()).isTrue();
        assertThat(p.withdrawalCount()).isEqualTo(2);
        assertThat(p.totalAmount()).isEqualByComparingTo("3500.50");
        assertThat(p.files()).hasSize(1);
        assertThat(p.lines()).extracting(Line::transferType).containsExactly("INTRABANK", "DOMESTIC");
        assertThat(p.lines().get(1).swiftCode()).isEqualTo("BCEYLKLX001");
        verifyNoInteractions(storage, exports);
    }

    @Test void previewListsEveryProblem() {
        withdrawal(1, "2000", 2L, 20L, "1234567").setCountryCode("GB");
        withdrawal(2, "2000", null, null, "AB12345").setManualBankName("Typed Bank");
        withdrawal(3, "2000", 1L, null, "12345678901");
        withdrawal(4, "2000", 1L, null, "1234567").setAccountHolderName("කමල්");
        withdrawal(5, "2000", 1L, null, "1234567");
        rows.get(5L).setFundingMode("MOCK");
        withdrawal(6, "2000", 1L, null, "1234567");
        rows.get(6L).setStatus("PAID");
        var p = service.preview(new Selection(List.of(1L, 2L, 3L, 4L, 5L, 6L, 99L)));
        assertThat(p.valid()).isFalse();
        assertThat(p.problems()).extracting(Problem::code).contains("BANK_NOT_SRI_LANKA", "SWIFT_CODE_INVALID",
                "ACCOUNT_NUMBER_INVALID", "ACCOUNT_HOLDER_NAME_INVALID", "TEST_MONEY", "WITHDRAWAL_NOT_PROCESSING",
                "WITHDRAWAL_NOT_FOUND");
        assertThat(p.problems()).filteredOn(x -> x.withdrawalId() == 2L).extracting(Problem::code)
                .contains("ACCOUNT_NUMBER_INVALID", "SWIFT_CODE_INVALID");
    }

    @Test void generateSplitsAtTheLimitAndMovesWithdrawalsToPaymasterGenerated() {
        withdrawal(1, "6000000.00", 1L, null, "8220021514");
        withdrawal(2, "5000000.00", 2L, 20L, "100153706409");
        withdrawal(3, "4000000.00", 1L, null, "8220021515");
        var export = service.generate(9L, new Selection(List.of(1L, 2L, 3L)));
        assertThat(export.fileCount()).isEqualTo(2);
        assertThat(export.files()).extracting(FileView::withdrawalCount).containsExactly(1, 2);
        assertThat(export.files().get(0).fileName()).matches("BTHERE Payout -\\d{2}[A-Z][a-z]{2}\\d{2}-7-1\\.txt");
        assertThat(rows.values()).allSatisfy(w -> assertThat(w.getStatus()).isEqualTo("PAYMASTER_GENERATED"));
        assertThat(rows.get(1L).getPaymasterFileId()).isEqualTo(100L);
        assertThat(rows.get(3L).getPaymasterFileId()).isEqualTo(101L);
        String second = new String(stored.get("k1"), PaymasterFormat.CP1252);
        assertThat(second).startsWith("100153706409|5,000,000.00|BCEYLKLX001|").contains("|WD2|")
                .contains("\r\n8220021515|4,000,000.00|");
        assertThat(itemRows).extracting(PaymasterExportItem::getAccountLast4).containsExactly("1514", "6409", "1515");
    }

    @Test void generateStoresNothingWhenAnyWithdrawalFails() {
        withdrawal(1, "2000", 1L, null, "8220021514");
        withdrawal(2, "2000", null, null, "AB12");
        assertThatThrownBy(() -> service.generate(9L, new Selection(List.of(1L, 2L))))
                .isInstanceOf(InvalidFieldsException.class);
        verifyNoInteractions(storage, exports, files);
        assertThat(rows.get(1L).getStatus()).isEqualTo("PROCESSING");
    }

    @Test void downloadWithConfirmMovesTheFileAndWithdrawalsToPaymentProcessing() {
        withdrawal(1, "2000", 1L, null, "8220021514");
        service.generate(9L, new Selection(List.of(1L)));
        var plain = service.download(9L, 100L, false);
        assertThat(plain.fileName()).endsWith("-7-1.txt");
        assertThat(fileRows.get(100L).getStatus()).isEqualTo("GENERATED");
        service.download(9L, 100L, true);
        assertThat(fileRows.get(100L).getStatus()).isEqualTo("PAYMENT_PROCESSING");
        assertThat(fileRows.get(100L).getDownloadCount()).isEqualTo(2);
        assertThat(rows.get(1L).getStatus()).isEqualTo("PAYMENT_PROCESSING");
        assertThatThrownBy(() -> service.cancel(9L, 100L)).isInstanceOf(ConflictException.class);

        stored.put("k0", "changed".getBytes());
        assertThatThrownBy(() -> service.download(9L, 100L, false)).isInstanceOf(ConflictException.class)
                .hasMessageContaining("integrity");
    }

    @Test void cancelPutsWithdrawalsBackToProcessing() {
        withdrawal(1, "2000", 1L, null, "8220021514");
        service.generate(9L, new Selection(List.of(1L)));
        var file = service.cancel(9L, 100L);
        assertThat(file.status()).isEqualTo("CANCELLED");
        assertThat(rows.get(1L).getStatus()).isEqualTo("PROCESSING");
        assertThat(rows.get(1L).getPaymasterFileId()).isNull();
        assertThatThrownBy(() -> service.download(9L, 100L, true)).isInstanceOf(ConflictException.class);
    }

    @Test void markFilePaidNeedsPaymentProcessingAndPaysEachWithdrawal() {
        withdrawal(1, "2000", 1L, null, "8220021514");
        withdrawal(2, "3000", 1L, null, "8220021515");
        service.generate(9L, new Selection(List.of(1L, 2L)));
        assertThatThrownBy(() -> service.markFilePaid(9L, 100L, new MarkFilePaid("REF1")))
                .isInstanceOf(ConflictException.class);
        service.markProcessing(9L, 100L);
        rows.get(2L).setStatus("PAID");
        var result = service.markFilePaid(9L, 100L, new MarkFilePaid("REF1"));
        assertThat(result.paidNow()).isEqualTo(1);
        assertThat(result.alreadyPaid()).isEqualTo(1);
        verify(withdrawalService).markPaid(9L, 1L, new MarkPaid("REF1"));
        verify(withdrawalService, never()).markPaid(eq(9L), eq(2L), any());
    }
}

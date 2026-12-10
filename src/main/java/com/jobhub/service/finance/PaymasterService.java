package com.jobhub.service.finance;

import com.jobhub.dto.customer.PaymasterApi.*;
import com.jobhub.dto.customer.WithdrawalsApi.MarkPaid;
import com.jobhub.entity.finance.*;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.FundingModes;
import com.jobhub.repository.finance.*;
import com.jobhub.service.audit.AuditService;
import com.jobhub.service.finance.PaymasterFormat.Texts;
import com.jobhub.service.finance.PaymasterFormat.Transfer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.jobhub.dto.customer.PaymasterApi.*;
import static com.jobhub.dto.customer.WithdrawalsApi.*;

/**
 * Paymaster: a finance admin selects PROCESSING withdrawals and generates Commercial Bank One-To-Many files from them.
 *
 * <p>Preview runs every check and changes nothing. Generate repeats the checks, and only when none fail does it
 * split the withdrawals into files of at most the file limit, store each file privately with its SHA-256, and move the
 * withdrawals to PAYMASTER_GENERATED. Downloading a file (and confirming) moves the file and its withdrawals to
 * PAYMENT_PROCESSING; they can then be marked PAID, one by one or for the whole file. A GENERATED file can be
 * cancelled, which puts its withdrawals back to PROCESSING. Sri Lankan banks and LKR only. See docs/PAYMASTER_API.md.
 */
@Service
@Transactional(readOnly = true)
public class PaymasterService {
    static final int SELECTION_MAX = 500;
    static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");
    static final String INTRABANK = "INTRABANK", DOMESTIC = "DOMESTIC";

    private final WalletWithdrawalRepository withdrawals;
    private final GatewayIntentRepository intents;
    private final PaymentInstrumentRepository instruments;
    private final BankAccountDetailRepository details;
    private final BankRepository banks;
    private final BankBranchRepository branches;
    private final BankAccountCipher cipher;
    private final PaymasterExportRepository exports;
    private final PaymasterExportFileRepository files;
    private final PaymasterExportItemRepository items;
    private final PaymasterFileStorage storage;
    private final WithdrawalService withdrawalService;
    private final AuditService audit;
    private final BigDecimal maxFileAmount;
    private final Texts texts;
    private final String intrabankBankCode, intrabankSwiftPrefix, filePrefix;
    private final boolean allowTestMoney;

    public PaymasterService(WalletWithdrawalRepository withdrawals, GatewayIntentRepository intents,
                            PaymentInstrumentRepository instruments, BankAccountDetailRepository details,
                            BankRepository banks, BankBranchRepository branches, BankAccountCipher cipher,
                            PaymasterExportRepository exports, PaymasterExportFileRepository files,
                            PaymasterExportItemRepository items, PaymasterFileStorage storage,
                            WithdrawalService withdrawalService, AuditService audit,
                            @Value("${paymaster.max-file-amount:10000000.00}") BigDecimal maxFileAmount,
                            @Value("${paymaster.sender-description:BTHERE PAYOUT}") String sender,
                            @Value("${paymaster.beneficiary-description:BTHERE WITHDRAWAL}") String beneficiary,
                            @Value("${paymaster.purpose-code:784001}") String purposeCode,
                            @Value("${paymaster.purpose-description:CONSULTANCY FEES LEGAL CHARGES AND SALARIES}") String purposeDescription,
                            @Value("${paymaster.intrabank-bank-code:COMBANK}") String intrabankBankCode,
                            @Value("${paymaster.intrabank-swift-prefix:CCEYLK}") String intrabankSwiftPrefix,
                            @Value("${paymaster.file-prefix:BTHERE Payout}") String filePrefix,
                            @Value("${paymaster.allow-test-money:false}") boolean allowTestMoney) {
        this.withdrawals = withdrawals; this.intents = intents; this.instruments = instruments; this.details = details;
        this.banks = banks; this.branches = branches; this.cipher = cipher; this.exports = exports; this.files = files;
        this.items = items; this.storage = storage; this.withdrawalService = withdrawalService; this.audit = audit;
        if (maxFileAmount == null || maxFileAmount.signum() <= 0 || maxFileAmount.scale() > 2)
            throw new IllegalStateException("paymaster.max-file-amount must be a positive amount with at most 2 decimals");
        for (String text : List.of(sender, beneficiary))
            if (!PaymasterFormat.safeText(text) || text.trim().length() > PaymasterFormat.DESCRIPTION_MAX)
                throw new IllegalStateException("Paymaster descriptions must be 1-30 windows-1252 characters without |");
        if (purposeCode == null || !purposeCode.matches("\\d{6}") || !PaymasterFormat.safeText(purposeDescription))
            throw new IllegalStateException("paymaster.purpose-code must be 6 digits and purpose-description text");
        this.maxFileAmount = maxFileAmount.setScale(2, RoundingMode.UNNECESSARY);
        this.texts = new Texts(sender.trim(), beneficiary.trim(), purposeCode, purposeDescription.trim());
        this.intrabankBankCode = intrabankBankCode.trim();
        this.intrabankSwiftPrefix = intrabankSwiftPrefix.trim().toUpperCase(Locale.ROOT);
        this.filePrefix = filePrefix.trim();
        this.allowTestMoney = allowTestMoney;
    }

    // ---------- preview / generate ----------

    public Preview preview(Selection selection) {
        List<Long> ids = ids(selection);
        return analyze(ids, withdrawals.findAllById(ids)).preview;
    }

    @Transactional
    public ExportView generate(Long adminId, Selection selection) {
        List<Long> ids = ids(selection);
        var analysis = analyze(ids, lockAll(ids));
        if (!analysis.preview.valid()) {
            Map<String, String> errors = new LinkedHashMap<>();
            for (Problem p : analysis.preview.problems())
                errors.merge(p.withdrawalId() == null ? "withdrawalIds" : "withdrawal." + p.withdrawalId(),
                        p.message(), (a, b) -> a + "; " + b);
            throw new InvalidFieldsException("Some selected withdrawals cannot go in a Paymaster file",
                    "PAYMASTER_VALIDATION_FAILED", errors);
        }
        List<List<Planned>> parts = PaymasterFormat.split(analysis.planned, p -> p.transfer.amount(), maxFileAmount);

        var export = new PaymasterExport();
        export.setFormatCode(PaymasterFormat.FORMAT_CODE); export.setCurrencyCode("LKR");
        export.setMaxFileAmount(maxFileAmount); export.setSenderDescription(texts.sender());
        export.setBeneficiaryDescription(texts.beneficiary()); export.setPurposeCode(texts.purposeCode());
        export.setPurposeDescription(texts.purposeDescription());
        export.setTotalAmount(analysis.preview.totalAmount()); export.setWithdrawalCount(analysis.planned.size());
        export.setFileCount(parts.size()); export.setGeneratedByUserId(adminId);
        export = exports.save(export);

        LocalDate today = LocalDate.now(COLOMBO);
        Map<Long, WalletWithdrawal> byId = analysis.rows;
        List<String> uploaded = new ArrayList<>();
        List<PaymasterExportFile> saved = new ArrayList<>();
        try {
            for (int i = 0; i < parts.size(); i++) {
                List<Planned> part = parts.get(i);
                String name = PaymasterFormat.fileName(filePrefix, today, export.getExportId(), i + 1);
                byte[] content = PaymasterFormat.render(part.stream().map(p -> p.transfer).toList(), texts);
                String key = storage.put(export.getExportId(), name, content);
                uploaded.add(key);

                var file = new PaymasterExportFile();
                file.setExportId(export.getExportId()); file.setFileSequence(i + 1); file.setFileName(name);
                file.setStatus(FILE_GENERATED); file.setFileAmount(sum(part)); file.setWithdrawalCount(part.size());
                file.setStorageKey(key); file.setSha256(PaymasterFormat.sha256(content));
                file.setSizeBytes((long) content.length); file.setDownloadCount(0);
                file = files.save(file);
                saved.add(file);

                int line = 1;
                List<PaymasterExportItem> rows = new ArrayList<>();
                for (Planned p : part) {
                    var item = new PaymasterExportItem();
                    item.setFileId(file.getFileId()); item.setLineNumber(line++);
                    item.setWithdrawalId(p.transfer.withdrawalId()); item.setUserId(p.userId);
                    item.setTransferType(p.transfer.intrabank() ? INTRABANK : DOMESTIC);
                    item.setAmount(p.transfer.amount()); item.setAccountLast4(last4(p.transfer.accountNumber()));
                    item.setAccountHolderName(p.transfer.holderName()); item.setBankName(p.bankName);
                    item.setSwiftCode(p.transfer.intrabank() ? null : p.transfer.swiftCode());
                    item.setReference(p.transfer.reference());
                    rows.add(item);

                    WalletWithdrawal w = byId.get(p.transfer.withdrawalId());
                    w.setStatus(PAYMASTER_GENERATED); w.setPaymasterFileId(file.getFileId());
                }
                items.saveAll(rows);
            }
            withdrawals.saveAll(byId.values());
        } catch (RuntimeException e) {
            uploaded.forEach(storage::deleteQuietly);
            throw e;
        }
        audit.record(adminId, "PAYMASTER_GENERATED", "PAYMASTER_EXPORT", export.getExportId(), null,
                Map.of("withdrawalIds", ids, "totalAmount", export.getTotalAmount(), "fileCount", parts.size()));
        return exportView(export, saved, paidCounts(saved));
    }

    // ---------- history ----------

    public Page<ExportView> exports(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("page >= 0 and size 1-100 are required");
        var rows = exports.findAllByOrderByExportIdDesc(PageRequest.of(page, size));
        var ids = rows.getContent().stream().map(PaymasterExport::getExportId).toList();
        var fileRows = ids.isEmpty() ? List.<PaymasterExportFile>of() : files.findAllByExportIdInOrderByExportIdDescFileSequenceAsc(ids);
        var paid = paidCounts(fileRows);
        var byExport = fileRows.stream().collect(Collectors.groupingBy(PaymasterExportFile::getExportId));
        return rows.map(e -> exportView(e, byExport.getOrDefault(e.getExportId(), List.of()), paid));
    }

    public FileDetail file(Long fileId) {
        var file = files.findById(fileId).orElseThrow(() -> new ResourceNotFoundException("Paymaster file not found"));
        var rows = items.findAllByFileIdOrderByLineNumberAsc(fileId);
        Map<Long, WalletWithdrawal> current = new HashMap<>();
        withdrawals.findAllById(rows.stream().map(PaymasterExportItem::getWithdrawalId).toList())
                .forEach(w -> current.put(w.getIntentId(), w));
        var list = rows.stream().map(i -> {
            var w = current.get(i.getWithdrawalId());
            boolean inThisFile = w != null && fileId.equals(w.getPaymasterFileId());
            return new FileItem(i.getLineNumber(), i.getWithdrawalId(), i.getUserId(), i.getTransferType(), i.getAmount(),
                    i.getAccountHolderName(), i.getBankName(), i.getAccountLast4(), i.getSwiftCode(), i.getReference(),
                    w == null ? null : w.getStatus(), inThisFile ? w.getBankReference() : null);
        }).toList();
        return new FileDetail(fileView(file, paidCounts(List.of(file))), list);
    }

    // ---------- file actions ----------

    /**
     * Returns the stored file after checking its SHA-256 (409 if it changed). markProcessing on a GENERATED file moves
     * it and its withdrawals to PAYMENT_PROCESSING, so they can be marked paid. Every download is audited.
     */
    @Transactional
    public Download download(Long adminId, Long fileId, boolean markProcessing) {
        var file = lockFile(fileId);
        if (FILE_CANCELLED.equals(file.getStatus()))
            throw new ConflictException("This Paymaster file was cancelled", "PAYMASTER_FILE_CANCELLED");
        byte[] content = storage.get(file.getStorageKey());
        if (!PaymasterFormat.sha256(content).equalsIgnoreCase(file.getSha256()))
            throw new ConflictException("The stored Paymaster file failed its integrity check", "PAYMASTER_FILE_CHANGED");
        file.setDownloadCount(file.getDownloadCount() + 1);
        file.setLastDownloadedByUserId(adminId); file.setLastDownloadedAt(Instant.now());
        if (markProcessing && FILE_GENERATED.equals(file.getStatus())) toProcessing(adminId, file);
        files.save(file);
        audit.record(adminId, "PAYMASTER_FILE_DOWNLOADED", "PAYMASTER_FILE", fileId, null,
                Map.of("fileName", file.getFileName(), "sha256", file.getSha256(), "status", file.getStatus()));
        return new Download(file.getFileName(), content, file.getSha256());
    }

    /** The file is being uploaded to the bank: it and its withdrawals become PAYMENT_PROCESSING. Repeating is a no-op. */
    @Transactional
    public FileView markProcessing(Long adminId, Long fileId) {
        var file = lockFile(fileId);
        if (FILE_GENERATED.equals(file.getStatus())) { toProcessing(adminId, file); files.save(file); }
        else if (!FILE_PROCESSING.equals(file.getStatus()))
            throw new ConflictException("This Paymaster file was cancelled", "PAYMASTER_FILE_CANCELLED");
        return fileView(file, paidCounts(List.of(file)));
    }

    /** Only before the bank has it (GENERATED): the file is cancelled and its withdrawals go back to PROCESSING. */
    @Transactional
    public FileView cancel(Long adminId, Long fileId) {
        var file = lockFile(fileId);
        if (FILE_CANCELLED.equals(file.getStatus())) return fileView(file, Map.of());
        if (!FILE_GENERATED.equals(file.getStatus()))
            throw new ConflictException("Only a file that is not yet payment processing can be cancelled",
                    "PAYMASTER_FILE_NOT_CANCELLABLE");
        var rows = lockAll(withdrawals.findAllByPaymasterFileIdOrderByIntentIdAsc(fileId).stream()
                .map(WalletWithdrawal::getIntentId).toList());
        for (var w : rows) {
            if (!PAYMASTER_GENERATED.equals(w.getStatus()) || !fileId.equals(w.getPaymasterFileId()))
                throw new IllegalStateException("Withdrawal " + w.getIntentId() + " is not in this file");
            w.setStatus(PROCESSING); w.setPaymasterFileId(null);
        }
        withdrawals.saveAll(rows);
        file.setStatus(FILE_CANCELLED); file.setCancelledByUserId(adminId); file.setCancelledAt(Instant.now());
        files.save(file);
        audit.record(adminId, "PAYMASTER_FILE_CANCELLED", "PAYMASTER_FILE", fileId, Map.of("status", FILE_GENERATED),
                Map.of("status", FILE_CANCELLED, "withdrawalIds", rows.stream().map(WalletWithdrawal::getIntentId).toList()));
        return fileView(file, Map.of());
    }

    /** Marks every PAYMENT_PROCESSING withdrawal in the file paid with one bank reference. */
    @Transactional
    public FilePaidResult markFilePaid(Long adminId, Long fileId, MarkFilePaid input) {
        var file = lockFile(fileId);
        if (!FILE_PROCESSING.equals(file.getStatus()))
            throw new ConflictException(FILE_GENERATED.equals(file.getStatus())
                    ? "Download the file and mark it payment processing first" : "This Paymaster file was cancelled",
                    "PAYMASTER_FILE_NOT_PROCESSING");
        int now = 0, already = 0;
        for (var w : withdrawals.findAllByPaymasterFileIdOrderByIntentIdAsc(fileId)) {
            if (PAID.equals(w.getStatus())) { already++; continue; }
            withdrawalService.markPaid(adminId, w.getIntentId(), new MarkPaid(input == null ? null : input.bankReference()));
            now++;
        }
        return new FilePaidResult(fileView(file, paidCounts(List.of(file))), now, already);
    }

    // ---------- analysis ----------

    private record Planned(Transfer transfer, Long userId, String bankName) {}

    private record Analysis(Preview preview, List<Planned> planned, Map<Long, WalletWithdrawal> rows) {}

    private Analysis analyze(List<Long> ids, List<WalletWithdrawal> found) {
        Map<Long, WalletWithdrawal> rows = new LinkedHashMap<>();
        found.forEach(w -> rows.put(w.getIntentId(), w));
        var intentById = byId(intents.findAllById(rows.keySet()), GatewayIntent::getIntentId);
        var methodIds = intentById.values().stream().map(GatewayIntent::getMethodId).filter(Objects::nonNull).distinct().toList();
        var methodById = methodIds.isEmpty() ? Map.<Long, PaymentInstrument>of()
                : byId(instruments.findAllByMethodIdIn(methodIds), PaymentInstrument::getMethodId);
        var detailById = byId(details.findAllById(methodIds), BankAccountDetail::getMethodId);
        var bankById = byId(banks.findAllById(detailById.values().stream().map(BankAccountDetail::getBankId)
                .filter(Objects::nonNull).distinct().toList()), Bank::getBankId);
        var branchById = byId(branches.findAllById(detailById.values().stream().map(BankAccountDetail::getBranchId)
                .filter(Objects::nonNull).distinct().toList()), BankBranch::getBranchId);

        List<Problem> problems = new ArrayList<>();
        List<Line> lines = new ArrayList<>();
        List<Planned> planned = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        if (ids.isEmpty()) problems.add(new Problem(null, "NO_WITHDRAWALS", "Select at least one withdrawal"));

        for (Long id : ids) {
            List<Problem> mine = new ArrayList<>();
            WalletWithdrawal w = rows.get(id);
            GatewayIntent intent = w == null ? null : intentById.get(id);
            if (w == null || intent == null) {
                mine.add(problem(id, "WITHDRAWAL_NOT_FOUND", "Withdrawal not found"));
                lines.add(new Line(id, null, null, null, null, null, null, mine));
                problems.addAll(mine);
                continue;
            }
            if (!PROCESSING.equals(w.getStatus()))
                mine.add(problem(id, "WITHDRAWAL_NOT_PROCESSING", "Withdrawal is " + w.getStatus()));
            if (!allowTestMoney && !FundingModes.liveCard(w.getFundingMode()))
                mine.add(problem(id, "TEST_MONEY", "Test money cannot be paid by bank file"));
            if (!"LKR".equals(intent.getCurrencyCode()))
                mine.add(problem(id, "CURRENCY_NOT_LKR", "Only LKR withdrawals can be paid by Paymaster"));
            BigDecimal amount = amount(intent.getAmount());
            if (amount == null) mine.add(problem(id, "AMOUNT_INVALID", "Amount must be above zero with at most 2 decimals"));
            else if (amount.compareTo(maxFileAmount) > 0)
                mine.add(problem(id, "AMOUNT_EXCEEDS_FILE_LIMIT", "Amount is above the file limit of LKR "
                        + PaymasterFormat.amount(maxFileAmount)));

            PaymentInstrument method = methodById.get(intent.getMethodId());
            BankAccountDetail d = method == null || !BankAccountService.PROVIDER.equals(method.getProvider())
                    ? null : detailById.get(method.getMethodId());
            String bankName = null, last4 = null, swift = null, holder = null;
            boolean intrabank = false;
            String accountNumber = null;
            if (d == null) {
                mine.add(problem(id, "BANK_ACCOUNT_MISSING", "No bank account on this withdrawal"));
            } else {
                Bank bank = d.getBankId() == null ? null : bankById.get(d.getBankId());
                BankBranch branch = d.getBranchId() == null ? null : branchById.get(d.getBranchId());
                bankName = bank != null ? bank.getName() : d.getManualBankName();
                last4 = d.getAccountNumberLast4();
                holder = d.getAccountHolderName() == null ? null : d.getAccountHolderName().trim();
                String manualSwift = upper(d.getManualSwiftCode());
                swift = branch != null && branch.getSwiftCode() != null ? upper(branch.getSwiftCode())
                        : bank != null && bank.getSwiftCode() != null ? upper(bank.getSwiftCode()) : manualSwift;
                intrabank = bank != null ? intrabankBankCode.equalsIgnoreCase(bank.getCode())
                        : swift != null && swift.startsWith(intrabankSwiftPrefix);

                if (!"LK".equals(d.getCountryCode()) || (bank != null && !"LK".equals(bank.getCountryCode())))
                    mine.add(problem(id, "BANK_NOT_SRI_LANKA", "Only Sri Lankan bank accounts can be paid by Paymaster"));
                if (bank != null && !"ACTIVE".equals(bank.getStatus()))
                    mine.add(problem(id, "BANK_INACTIVE", "The bank is disabled"));
                if (branch != null && !"ACTIVE".equals(branch.getStatus()))
                    mine.add(problem(id, "BRANCH_INACTIVE", "The bank branch is disabled"));
                accountNumber = accountNumber(w.getUserId(), d);
                int max = intrabank ? PaymasterFormat.INTRABANK_ACCOUNT_MAX : PaymasterFormat.DOMESTIC_ACCOUNT_MAX;
                if (accountNumber == null || !PaymasterFormat.DIGITS.matcher(accountNumber).matches() || accountNumber.length() > max)
                    mine.add(problem(id, "ACCOUNT_NUMBER_INVALID", "Account number must be digits only, at most " + max));
                if (!PaymasterFormat.safeText(holder) || PaymasterFormat.beneficiaryName(holder).isEmpty()
                        || !holder.matches("[A-Za-z0-9 .'-]+"))
                    mine.add(problem(id, "ACCOUNT_HOLDER_NAME_INVALID", "Account holder name must use English letters"));
                if (!intrabank && (swift == null || !PaymasterFormat.LK_SWIFT.matcher(swift).matches()))
                    mine.add(problem(id, "SWIFT_CODE_INVALID", "The bank has no valid Sri Lankan SWIFT code"));
            }
            String type = d == null ? null : intrabank ? INTRABANK : DOMESTIC;
            lines.add(new Line(id, holder, type, amount, bankName, last4, intrabank ? null : swift, mine));
            problems.addAll(mine);
            if (mine.isEmpty()) {
                planned.add(new Planned(new Transfer(id, intrabank, accountNumber, amount, swift, holder, "WD" + id),
                        w.getUserId(), bankName));
                total = total.add(amount);
            }
        }
        boolean valid = problems.isEmpty();
        List<PlannedFile> plannedFiles = new ArrayList<>();
        if (!planned.isEmpty()) {
            var parts = PaymasterFormat.split(planned, p -> p.transfer.amount(), maxFileAmount);
            for (int i = 0; i < parts.size(); i++) plannedFiles.add(new PlannedFile(i + 1, sum(parts.get(i)), parts.get(i).size()));
        }
        var preview = new Preview(valid, total.setScale(2, RoundingMode.UNNECESSARY), planned.size(), maxFileAmount,
                plannedFiles, problems, lines);
        return new Analysis(preview, planned, rows);
    }

    private String accountNumber(Long userId, BankAccountDetail d) {
        try {
            String n = cipher.decrypt(userId, d.getAccountNumberCiphertext());
            return n == null ? null : n.replaceAll("[\\s-]", "");
        } catch (RuntimeException e) { return null; }
    }

    // ---------- helpers ----------

    private void toProcessing(Long adminId, PaymasterExportFile file) {
        var rows = lockAll(withdrawals.findAllByPaymasterFileIdOrderByIntentIdAsc(file.getFileId()).stream()
                .map(WalletWithdrawal::getIntentId).toList());
        for (var w : rows) if (PAYMASTER_GENERATED.equals(w.getStatus())) w.setStatus(PAYMENT_PROCESSING);
        withdrawals.saveAll(rows);
        file.setStatus(FILE_PROCESSING); file.setProcessingByUserId(adminId); file.setProcessingAt(Instant.now());
        audit.record(adminId, "PAYMASTER_FILE_PROCESSING", "PAYMASTER_FILE", file.getFileId(),
                Map.of("status", FILE_GENERATED), Map.of("status", FILE_PROCESSING,
                        "withdrawalIds", rows.stream().map(WalletWithdrawal::getIntentId).toList()));
    }

    private List<WalletWithdrawal> lockAll(List<Long> ids) {
        return ids.isEmpty() ? List.of() : withdrawals.lockAllById(ids);
    }

    private PaymasterExportFile lockFile(Long fileId) {
        return files.lockById(fileId).orElseThrow(() -> new ResourceNotFoundException("Paymaster file not found"));
    }

    private Map<Long, Integer> paidCounts(List<PaymasterExportFile> list) {
        Map<Long, Integer> result = new HashMap<>();
        if (list.isEmpty()) return result;
        for (var w : withdrawals.findAllByPaymasterFileIdIn(list.stream().map(PaymasterExportFile::getFileId).toList()))
            if (PAID.equals(w.getStatus())) result.merge(w.getPaymasterFileId(), 1, Integer::sum);
        return result;
    }

    private ExportView exportView(PaymasterExport e, List<PaymasterExportFile> list, Map<Long, Integer> paid) {
        return new ExportView(e.getExportId(), e.getTotalAmount(), e.getWithdrawalCount(), e.getFileCount(),
                e.getSenderDescription(), e.getPurposeCode(), e.getGeneratedByUserId(),
                e.getCreatedAt() == null ? null : e.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant(),
                list.stream().map(f -> fileView(f, paid)).toList());
    }

    private FileView fileView(PaymasterExportFile f, Map<Long, Integer> paid) {
        int paidCount = paid.getOrDefault(f.getFileId(), 0);
        String status = FILE_PROCESSING.equals(f.getStatus()) && paidCount >= f.getWithdrawalCount() ? FILE_PAID : f.getStatus();
        return new FileView(f.getFileId(), f.getExportId(), f.getFileSequence(), f.getFileName(), status, f.getFileAmount(),
                f.getWithdrawalCount(), paidCount, f.getSha256(), f.getSizeBytes(), f.getDownloadCount(),
                f.getLastDownloadedAt(), f.getProcessingByUserId(), f.getProcessingAt(), f.getCancelledByUserId(),
                f.getCancelledAt());
    }

    private static List<Long> ids(Selection selection) {
        List<Long> raw = selection == null || selection.withdrawalIds() == null ? List.of() : selection.withdrawalIds();
        List<Long> ids = raw.stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (ids.size() > SELECTION_MAX)
            throw new IllegalArgumentException("Select at most " + SELECTION_MAX + " withdrawals");
        if (ids.stream().anyMatch(id -> id <= 0)) throw new IllegalArgumentException("withdrawalIds must be positive");
        return ids;
    }

    private static BigDecimal amount(BigDecimal v) {
        if (v == null || v.signum() <= 0) return null;
        try { return v.setScale(2, RoundingMode.UNNECESSARY); } catch (ArithmeticException e) { return null; }
    }

    private static BigDecimal sum(List<Planned> part) {
        return part.stream().map(p -> p.transfer.amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String last4(String n) { return n.length() <= 4 ? n : n.substring(n.length() - 4); }

    private static String upper(String v) {
        return v == null || v.isBlank() ? null : v.trim().toUpperCase(Locale.ROOT);
    }

    private static Problem problem(Long id, String code, String message) { return new Problem(id, code, message); }

    private static <T> Map<Long, T> byId(Iterable<T> values, Function<T, Long> id) {
        Map<Long, T> result = new HashMap<>();
        values.forEach(v -> result.put(id.apply(v), v));
        return result;
    }
}

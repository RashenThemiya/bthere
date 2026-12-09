package com.jobhub.dto.customer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Paymaster bank files built from selected withdrawals. See docs/PAYMASTER_API.md. */
public final class PaymasterApi {
    private PaymasterApi() {}

    public static final String FILE_GENERATED = "GENERATED", FILE_PROCESSING = "PAYMENT_PROCESSING",
            FILE_PAID = "PAID", FILE_CANCELLED = "CANCELLED";

    /** withdrawalIds: the PROCESSING withdrawals to put in the files (at most 500). */
    public record Selection(List<Long> withdrawalIds) {}

    /** A problem with one selected withdrawal (withdrawalId null for the whole selection). */
    public record Problem(Long withdrawalId, String code, String message) {}

    /** One line as it will be written. Only the last 4 digits of the account are shown. */
    public record Line(Long withdrawalId, String name, String transferType, BigDecimal amount, String bankName,
                       String accountLast4, String swiftCode, List<Problem> problems) {}

    public record PlannedFile(int sequence, BigDecimal amount, int withdrawalCount) {}

    /** Read-only check. valid: generate would succeed with this selection. */
    public record Preview(boolean valid, BigDecimal totalAmount, int withdrawalCount, BigDecimal maxFileAmount,
                          List<PlannedFile> files, List<Problem> problems, List<Line> lines) {}

    /** status: GENERATED, PAYMENT_PROCESSING, PAID (every withdrawal in it is paid) or CANCELLED. */
    public record FileView(Long fileId, Long exportId, int sequence, String fileName, String status, BigDecimal amount,
                           int withdrawalCount, int paidCount, String sha256, long sizeBytes, int downloadCount,
                           Instant lastDownloadedAt, Long processingByUserId, Instant processingAt,
                           Long cancelledByUserId, Instant cancelledAt) {}

    public record ExportView(Long exportId, BigDecimal totalAmount, int withdrawalCount, int fileCount,
                             String senderDescription, String purposeCode, Long generatedByUserId, Instant generatedAt,
                             List<FileView> files) {}

    public record FileItem(int lineNumber, Long withdrawalId, Long userId, String transferType, BigDecimal amount,
                           String accountHolderName, String bankName, String accountLast4, String swiftCode,
                           String reference, String withdrawalStatus, String bankReference) {}

    public record FileDetail(FileView file, List<FileItem> items) {}

    public record MarkFilePaid(String bankReference) {}

    /** Marking a file paid: how many withdrawals were paid now, and how many were already paid. */
    public record FilePaidResult(FileView file, int paidNow, int alreadyPaid) {}

    public record Download(String fileName, byte[] content, String sha256) {}
}

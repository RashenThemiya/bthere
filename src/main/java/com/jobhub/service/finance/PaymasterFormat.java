package com.jobhub.service.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Commercial Bank "One-To-Many" (Paymaster) upload file: one pipe-separated line per payment, windows-1252, CRLF after
 * every line, no byte-order mark. Intrabank (beneficiary at Commercial Bank) lines have 6 fields; domestic lines have 11.
 */
public final class PaymasterFormat {
    private PaymasterFormat() {}

    public static final String FORMAT_CODE = "COMBANK_ONE_TO_MANY";
    public static final Charset CP1252 = Charset.forName("windows-1252");
    public static final int INTRABANK_ACCOUNT_MAX = 10, DOMESTIC_ACCOUNT_MAX = 16, DESCRIPTION_MAX = 30;
    public static final Pattern DIGITS = Pattern.compile("\\d+");
    public static final Pattern LK_SWIFT = Pattern.compile("[A-Z]{4}LK[A-Z0-9]{2}([A-Z0-9]{3})?");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("ddMMMuu", Locale.ENGLISH);

    /** Fixed texts written on every line. */
    public record Texts(String sender, String beneficiary, String purposeCode, String purposeDescription) {}

    /** One payment. reference goes in the domestic "employee number" field (the withdrawal reference). */
    public record Transfer(Long withdrawalId, boolean intrabank, String accountNumber, BigDecimal amount,
                           String swiftCode, String holderName, String reference) {}

    public static String line(Transfer t, Texts texts) {
        List<String> fields = t.intrabank()
                ? List.of(t.accountNumber(), amount(t.amount()), up(texts.sender()), up(texts.beneficiary()),
                          up(texts.purposeCode()), up(texts.purposeDescription()))
                : List.of(t.accountNumber(), amount(t.amount()), up(t.swiftCode()), up(texts.sender()),
                          up(texts.beneficiary()), beneficiaryName(t.holderName()), up(t.reference()), up(texts.purposeCode()),
                          up(texts.purposeDescription()), "NRM", "SHA");
        return String.join("|", fields);
    }

    public static byte[] render(List<Transfer> lines, Texts texts) {
        StringBuilder sb = new StringBuilder();
        for (Transfer t : lines) sb.append(line(t, texts)).append("\r\n");
        return sb.toString().getBytes(CP1252);
    }

    /**
     * Fills files in order and starts a new one when the next payment would pass the limit (the limit itself is
     * allowed). A payment is never split; one larger than the limit is an error.
     */
    public static <T> List<List<T>> split(List<T> items, java.util.function.Function<T, BigDecimal> amountOf, BigDecimal max) {
        List<List<T>> files = new ArrayList<>();
        List<T> current = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        for (T item : items) {
            BigDecimal a = amountOf.apply(item);
            if (a.signum() <= 0 || a.compareTo(max) > 0) throw new IllegalArgumentException("Payment outside the file limit");
            if (!current.isEmpty() && sum.add(a).compareTo(max) > 0) {
                files.add(current);
                current = new ArrayList<>();
                sum = BigDecimal.ZERO;
            }
            current.add(item);
            sum = sum.add(a);
        }
        if (!current.isEmpty()) files.add(current);
        return files;
    }

    /** e.g. "BTHERE Payout -10Dec26-7-1.txt" (prefix, day, export id, file number). */
    public static String fileName(String prefix, LocalDate day, long exportId, int sequence) {
        return prefix + " -" + DAY.format(day) + "-" + exportId + "-" + sequence + ".txt";
    }

    /**
     * The bank accepts only letters, digits and spaces in the beneficiary name: "P.K.L.S. Dayananda" becomes
     * "P K L S DAYANANDA". Empty when nothing is left.
     */
    public static String beneficiaryName(String v) {
        if (v == null) return "";
        return String.join(" ", v.replaceAll("[^A-Za-z0-9]+", " ").trim().split(" +")).toUpperCase(Locale.ENGLISH);
    }

    /** Safe to write as a field: not blank, no pipe or line break, and encodable in windows-1252. */
    public static boolean safeText(String v) {
        return v != null && !v.isBlank() && v.indexOf('|') < 0 && v.indexOf('\r') < 0 && v.indexOf('\n') < 0
                && CP1252.newEncoder().canEncode(v);
    }

    public static String amount(BigDecimal v) {
        DecimalFormat df = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US));
        df.setRoundingMode(RoundingMode.HALF_UP);
        return df.format(v.setScale(2, RoundingMode.HALF_UP));
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String up(String v) { return v == null ? "" : v.trim().toUpperCase(Locale.ENGLISH); }
}

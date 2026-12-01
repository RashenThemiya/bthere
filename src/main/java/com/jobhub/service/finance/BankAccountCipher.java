package com.jobhub.service.finance;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Protects payout bank account numbers at rest. AES-256-GCM, bound to the owning user (associated data), so a stored
 * number cannot be moved to another account. A separate HMAC key gives a stable fingerprint for duplicate checks.
 * Uses BANK_ACCOUNT_ENCRYPTION_KEY when set; otherwise keys derived from BOOKING_VERIFICATION_KEY.
 * Never log the plain number or include it in exception messages.
 */
@Component
public class BankAccountCipher {
    private static final String VERSION = "v1:";
    private static final byte[] ENCRYPTION_LABEL = "jobhub bank account key v1".getBytes(StandardCharsets.UTF_8);
    private static final byte[] FINGERPRINT_LABEL = "jobhub bank account fingerprint v1".getBytes(StandardCharsets.UTF_8);
    private final String accountKey;
    private final String bookingKey;
    private final SecureRandom random = new SecureRandom();
    private volatile SecretKeySpec encryptionKey;
    private volatile SecretKeySpec fingerprintKey;

    public BankAccountCipher(@Value("${bank-account.encryption-key:}") String accountKey,
                             @Value("${booking.verification-key:}") String bookingKey) {
        this.accountKey = accountKey == null ? "" : accountKey.trim();
        this.bookingKey = bookingKey == null ? "" : bookingKey.trim();
    }

    public String encrypt(Long userId, String accountNumber) {
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey(), new GCMParameterSpec(128, iv));
            cipher.updateAAD(aad(userId));
            byte[] value = cipher.doFinal(accountNumber.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + value.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(value, 0, out, iv.length, value.length);
            return VERSION + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot protect bank account number", e);
        }
    }

    public String decrypt(Long userId, String stored) {
        if (stored == null || !stored.startsWith(VERSION)) throw new IllegalStateException("Unknown bank account format");
        try {
            byte[] data = Base64.getDecoder().decode(stored.substring(VERSION.length()));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), new GCMParameterSpec(128, Arrays.copyOf(data, 12)));
            cipher.updateAAD(aad(userId));
            return new String(cipher.doFinal(Arrays.copyOfRange(data, 12, data.length)), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Cannot read bank account number", e);
        }
    }

    /** Same country + bank code + account number gives the same value; reveals nothing without the key. */
    public String fingerprint(String countryCode, String bankCode, String accountNumber) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(fingerprintKey());
            return HexFormat.of().formatHex(mac.doFinal(
                    (countryCode + ":" + bankCode + ":" + accountNumber).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot fingerprint bank account", e);
        }
    }

    private static byte[] aad(Long userId) {
        return ("bank-account:" + userId).getBytes(StandardCharsets.UTF_8);
    }

    private SecretKeySpec encryptionKey() {
        SecretKeySpec current = encryptionKey;
        if (current != null) return current;
        synchronized (this) {
            if (encryptionKey == null) encryptionKey = new SecretKeySpec(derive(ENCRYPTION_LABEL), "AES");
            return encryptionKey;
        }
    }

    private SecretKeySpec fingerprintKey() {
        SecretKeySpec current = fingerprintKey;
        if (current != null) return current;
        synchronized (this) {
            if (fingerprintKey == null) fingerprintKey = new SecretKeySpec(derive(FINGERPRINT_LABEL), "HmacSHA256");
            return fingerprintKey;
        }
    }

    private byte[] derive(byte[] label) {
        byte[] base = !accountKey.isEmpty() ? decode32(accountKey, "BANK_ACCOUNT_ENCRYPTION_KEY")
                : decode32(bookingKey, "BANK_ACCOUNT_ENCRYPTION_KEY or BOOKING_VERIFICATION_KEY");
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(base, "HmacSHA256"));
            return mac.doFinal(label);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot derive bank account key", e);
        }
    }

    private static byte[] decode32(String value, String name) {
        try {
            byte[] bytes = Base64.getDecoder().decode(value);
            if (bytes.length == 32) return bytes;
        } catch (IllegalArgumentException ignored) {
            // reported below without echoing the value
        }
        throw new IllegalStateException(name + " must be a 32-byte base64 key");
    }
}

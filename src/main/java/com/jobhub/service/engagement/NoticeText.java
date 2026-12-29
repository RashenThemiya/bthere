package com.jobhub.service.engagement;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Specific, lock-screen-safe text: the item's name and what happened to it ("NIC Front approved", "Hospital Caregiver
 * service approved"). Used for the inbox row and, unchanged, for its FCM push. Never includes review notes, rejection
 * reasons, account numbers, message text, customer names, addresses or evidence values. Falls back to the generic
 * catalog text whenever the item cannot be read, so a notice is never blocked by a lookup.
 */
@Slf4j
@Component @RequiredArgsConstructor
public class NoticeText {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH);
    private final EntityManager em;

    /** General (non-booking) notices. operationKey tells which security change happened (password, email, phone). */
    public String[] general(String type, String referenceType, Long referenceId, String operationKey, Map<String, String> context) {
        String[] fallback = GeneralNoticeCatalog.text(type);
        try {
            String[] specific = specific(type, referenceType, referenceId, operationKey, context == null ? Map.of() : context);
            return specific == null ? fallback : clip(specific);
        } catch (RuntimeException e) {
            log.warn("Notice text lookup failed for {}: {}", type, e.getClass().getSimpleName());
            return fallback;
        }
    }

    /** Booking event text with the service name and start time; null keeps the caller's catalog text. */
    public String[] booking(String audience, String type, Long requestId, String[] base) {
        if (base == null || requestId == null) return base;
        try {
            var r = em.find(com.jobhub.entity.job.BookingRequest.class, requestId);
            if (r == null) return base;
            String service = optionName(r.getOptionId());
            String when = start(r.getPayloadJson());
            String what = service == null ? "booking" : service + " booking";
            String at = when == null ? "" : " for " + when;
            boolean provider = "PROVIDER".equals(audience);
            String[] t = switch (type) {
                case "BOOKING_OFFER" -> provider ? new String[]{"New " + (service == null ? "booking" : service) + " request",
                        "Requested" + at + ". Accept before the offer expires."} : null;
                case "OFFER_EXPIRED" -> provider ? new String[]{(service == null ? "Booking" : service) + " request expired",
                        "The request" + at + " expired before it was accepted."} : null;
                case "BOOKING_CONFIRMED" -> new String[]{cap(what) + " confirmed", provider
                        ? "The customer paid. Your booking" + at + " is confirmed."
                        : "Your booking" + at + " is confirmed. Open the app for the details."};
                case "BOOKING_CANCELLED_BY_CUSTOMER" -> new String[]{cap(what) + " cancelled by customer",
                        "The booking" + at + " was cancelled. Your slot is free again."};
                case "PROVIDER_BOOKING_AUTO_CANCELLED" -> new String[]{cap(what) + " cancelled automatically",
                        "The booking" + at + " was not started in time, so it was cancelled and the customer was refunded."};
                case "BOOKING_COMPLETED" -> new String[]{cap(what) + " completed", provider
                        ? "The customer confirmed the booking" + at + " is complete."
                        : "Your booking" + at + " is complete. You can rate your provider in the app."};
                case "PAYMENT_FAILED" -> provider ? new String[]{"Customer payment failed for " + what,
                        "The payment for the booking" + at + " did not go through. The customer can retry before the window closes."} : null;
                case "BOOKING_CANCELLED" -> provider ? null : new String[]{cap(what) + " cancelled",
                        "Your booking" + at + " was cancelled. Open the app for any refund to your wallet."};
                default -> null;
            };
            return t == null ? base : clip(t);
        } catch (RuntimeException e) {
            log.warn("Booking notice text lookup failed for {}: {}", type, e.getClass().getSimpleName());
            return base;
        }
    }

    private String[] specific(String type, String ref, Long id, String key, Map<String, String> ctx) {
        String status = ctx.get("status");
        return switch (type) {
            case "DOCUMENT_REVIEW_UPDATED" -> review(documentName(id), "document", status);
            case "SERVICE_REVIEW_UPDATED" -> review(optionNames(ctx.get("optionIds")), "service", status);
            case "SERVICE_APPLICATION_SUBMITTED" -> {
                String names = optionNames(ctx.get("optionIds"));
                yield names == null ? null : new String[]{names + " application submitted",
                        "Your " + names + " application was submitted for review. We will notify you of the decision."};
            }
            case "SKILL_REVIEW_UPDATED" -> review(skillName(id), "skill", status);
            case "CERTIFICATE_REVIEW_UPDATED" -> review(certificateName(id), "certificate", status);
            case "EDUCATION_REVIEW_UPDATED" -> review(educationName(id), "qualification", status);
            case "EVIDENCE_REVIEW_UPDATED" -> review(evidenceName(ref, id), "update", status);
            case "BANK_ACCOUNT_REVIEW_UPDATED" -> bank(id, status);
            case "WALLET_UPDATED" -> wallet(id);
            case "PENALTY_UPDATED" -> penalty(id, status);
            case "WITHDRAWAL_REQUESTED" -> withdrawal(id);
            case "ACCOUNT_RESTRICTION_UPDATED" -> account(ref, id);
            case "SECURITY_UPDATED" -> security(key != null ? key : scopeKey(ctx.get("scope")));
            case "BOOKING_REMINDER_DAY", "BOOKING_STARTING_SOON", "BOOKING_START_WINDOW_OPEN", "BOOKING_NOT_STARTED_WARNING",
                 "BOOKING_ENDING_SOON" -> reminder(type, ctx.get("scope"), id);
            case "SUPPORT_TICKET_UPDATED" -> id == null ? null : new String[]{"Support request #" + id + " updated",
                    "Your support request #" + id + " has " + (status == null ? "an update" : "a new status: " + words(status))
                            + ". Open the app to view it."};
            default -> null;
        };
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM 'at' h:mm a", Locale.ENGLISH);

    /** Booking reminders: service name and local times only. scope is the audience (CUSTOMER or PROVIDER). */
    String[] reminder(String type, String scope, Long requestId) {
        if (requestId == null) return null;
        var r = em.find(com.jobhub.entity.job.BookingRequest.class, requestId);
        var job = r == null || r.getJobId() == null ? null : em.find(com.jobhub.entity.job.Job.class, r.getJobId());
        if (job == null || job.getStartDatetime() == null) return null;
        boolean provider = "PROVIDER".equals(scope);
        String service = optionName(job.getServiceOptionId());
        String what = service == null ? "booking" : service + " booking";
        String start = job.getStartDatetime().format(TIME);
        String end = job.getExpectedEndDatetime() == null ? null : job.getExpectedEndDatetime().format(TIME);
        return switch (type) {
            case "BOOKING_REMINDER_DAY" -> new String[]{cap(what) + " tomorrow",
                    "Your " + what + " is on " + job.getStartDatetime().format(DAY) + (end == null ? "." : " until " + end + ".")};
            case "BOOKING_STARTING_SOON" -> new String[]{cap(what) + " starts at " + start, provider
                    ? "Your booking starts in about an hour. Plan to arrive on time."
                    : "Your booking starts in about an hour. Keep your start code ready."};
            case "BOOKING_START_WINDOW_OPEN" -> new String[]{cap(what) + " starts in 30 minutes", provider
                    ? "You can start your journey now. Ask the customer for the start code when you arrive."
                    : "You can now track your provider live in the app. Share your start code when they arrive."};
            case "BOOKING_NOT_STARTED_WARNING" -> {
                java.time.LocalDateTime cancelAt = job.getStartDatetime().plusMinutes(grace(job));
                String at = cancelAt.format(TIME);
                yield new String[]{cap(what) + " not started yet", provider
                        ? "Start the booking now. If it is not started by " + at + ", it is cancelled and a penalty may apply."
                        : "Your provider has not started yet. If they do not start by " + at + ", the booking is cancelled and you get a full refund."};
            }
            case "BOOKING_ENDING_SOON" -> new String[]{cap(what) + " ends " + (end == null ? "soon" : "at " + end), provider
                    ? "Your booking ends in about 15 minutes. Mark it complete in the app when you finish."
                    : "Your booking ends in about 15 minutes."};
            default -> null;
        };
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false) @org.springframework.context.annotation.Lazy
    private com.jobhub.service.customer.AutoCancelRules autoCancel;

    private int grace(com.jobhub.entity.job.Job job) {
        var option = job.getServiceOptionId() == null ? null : em.find(com.jobhub.entity.provider.ServiceOption.class, job.getServiceOptionId());
        return autoCancel != null ? autoCancel.graceMinutes(option)
                : option == null || option.getAutoCancelAfterMinutes() == null ? 60 : option.getAutoCancelAfterMinutes();
    }

    /** "NIC Front approved" / "NIC Front rejected" with a matching body; null name keeps the generic text. */
    static String[] review(String name, String noun, String status) {
        if (name == null || name.isBlank()) return null;
        String s = status == null ? "" : status.toUpperCase(Locale.ROOT);
        return switch (s) {
            case "APPROVED", "VERIFIED" -> new String[]{name + " approved", "Your " + name + " " + noun + " was approved."};
            case "REJECTED" -> new String[]{name + " rejected", "Your " + name + " " + noun + " was rejected. Open the app to see why and submit it again."};
            case "CHANGES_REQUESTED", "NEEDS_CHANGES", "RESUBMISSION_REQUIRED", "ACTION_REQUIRED" ->
                    new String[]{name + " needs changes", "Your " + name + " " + noun + " needs changes. Open the app to update it."};
            case "PENDING", "PENDING_REVIEW", "SUBMITTED", "IN_REVIEW", "UNDER_REVIEW" ->
                    new String[]{name + " under review", "Your " + name + " " + noun + " is being reviewed."};
            case "EXPIRED" -> new String[]{name + " expired", "Your " + name + " " + noun + " has expired. Open the app to renew it."};
            case "SUSPENDED", "INACTIVE" -> new String[]{name + " paused", "Your " + name + " " + noun + " was paused. Open the app for details."};
            default -> new String[]{name + " " + words(s), "Your " + name + " " + noun + " is now " + words(s) + "."};
        };
    }

    private String[] bank(Long methodId, String status) {
        var m = em.find(com.jobhub.entity.finance.PaymentInstrument.class, methodId);
        if (m == null) return null;
        // displayLabel is "Bank name •••• 1234": keep the bank name only.
        String label = m.getDisplayLabel() == null ? "" : m.getDisplayLabel().replaceAll("\\s*•+.*$", "").trim();
        String bank = label.isEmpty() ? "bank" : label;
        String s = status == null ? m.getStatus() : status;
        if ("VERIFIED".equals(s)) return new String[]{"Bank account verified", "Your " + bank + " account is verified. You can now withdraw to it."};
        if ("REJECTED".equals(s)) return new String[]{"Bank account rejected", "Your " + bank + " account was rejected. Open the app to see why and add it again."};
        return null;
    }

    private String[] wallet(Long operationId) {
        var op = em.find(com.jobhub.entity.finance.WalletOperation.class, operationId);
        if (op == null) return null;
        String booking = op.getJobId() == null ? "" : " for booking #" + op.getJobId();
        String amount = money(op.getCurrencyCode(), op.getAmount());
        return switch (op.getType() == null ? "" : op.getType()) {
            case "TOPUP" -> new String[]{"Wallet topped up", amount + " was added to your wallet."};
            case "TOPUP_REFUND" -> new String[]{"Top-up refunded", amount + " from a wallet top-up was refunded."};
            case "BOOKING_SETTLE" -> new String[]{"Booking payment settled", "The payment" + booking + " was settled in your wallet."};
            case "PROVIDER_PENALTY" -> new String[]{"Penalty collected", amount + " penalty" + booking + " was taken from your wallet."};
            case "PROVIDER_PENALTY_WAIVE" -> new String[]{"Penalty waived", "The penalty" + booking + " was waived."};
            case "WITHDRAW_RESERVE" -> new String[]{"Withdrawal on hold", amount + " is held for your withdrawal."};
            case "WITHDRAW_RELEASE" -> new String[]{"Withdrawal amount returned", amount + " was returned to your wallet balance."};
            case "WITHDRAW_SUCCESS" -> new String[]{"Withdrawal paid", amount + " was sent to your bank account."};
            default -> new String[]{"Wallet updated", "Your wallet changed" + booking + ". Open the app for details."};
        };
    }

    private String[] penalty(Long penaltyId, String status) {
        var p = em.find(com.jobhub.entity.job.ProviderPenalty.class, penaltyId);
        if (p == null) return null;
        String booking = p.getJobId() == null ? "" : " for booking #" + p.getJobId();
        String amount = money(p.getCurrencyCode(), p.getPenaltyAmount());
        String s = status == null ? p.getStatus() : status;
        return switch (s == null ? "" : s) {
            case "WAIVED" -> new String[]{"Penalty waived", "The " + amount + " penalty" + booking + " was waived."};
            case "COLLECTED", "PAID" -> new String[]{"Penalty paid", "The " + amount + " penalty" + booking + " was paid."};
            default -> new String[]{"Cancellation penalty " + amount, "A " + amount + " penalty was added" + booking + ". Open the app for details."};
        };
    }

    private String[] withdrawal(Long intentId) {
        var i = em.find(com.jobhub.entity.finance.GatewayIntent.class, intentId);
        if (i == null) return null;
        String amount = money(i.getCurrencyCode(), i.getAmount());
        return new String[]{"Withdrawal of " + amount + " requested", "We received your " + amount + " withdrawal request. We will notify you when it is sent."};
    }

    private String[] account(String ref, Long id) {
        String status = null;
        if ("USER".equals(ref)) {
            var u = em.find(com.jobhub.entity.auth.User.class, id);
            status = u == null ? null : u.getStatus();
        } else {
            var p = em.find(com.jobhub.entity.provider.ServiceProvider.class, id);
            status = p == null ? null : p.getStatus();
        }
        if (status == null) return null;
        return switch (status) {
            case "ACTIVE", "APPROVED" -> new String[]{"Account active", "Your account is active again. You can receive bookings."};
            case "SUSPENDED" -> new String[]{"Account suspended", "Your account was suspended. Open the app for details."};
            case "PAYMENT_HOLD" -> new String[]{"New bookings paused", "Pay your outstanding penalty to receive new bookings again."};
            case "BLOCKED", "DISABLED", "INACTIVE" -> new String[]{"Account disabled", "Your account was disabled. Contact support for help."};
            default -> new String[]{"Account " + words(status), "Your account status is now " + words(status) + "."};
        };
    }

    private static String scopeKey(String scope) {
        if (scope == null) return null;
        return switch (scope) {
            case "EMAIL" -> "email-change:"; case "PHONE" -> "phone-change:"; case "PASSWORD_SETUP" -> "password-setup:";
            case "PASSWORD" -> "password:"; default -> null;
        };
    }

    static String[] security(String key) {
        if (key == null) return null;
        if (key.startsWith("email-change:")) return new String[]{"Email address changed", "The email address on your account was changed. If this was not you, contact support."};
        if (key.startsWith("phone-change:")) return new String[]{"Phone number changed", "The phone number on your account was changed. If this was not you, contact support."};
        if (key.startsWith("password-setup:")) return new String[]{"Password set", "A password was set for your account. If this was not you, contact support."};
        if (key.startsWith("password") || key.startsWith("audit:")) return new String[]{"Password changed", "Your account password was changed. If this was not you, contact support."};
        return null;
    }

    // ---------- names ----------

    private String documentName(Long documentId) {
        var d = em.find(com.jobhub.entity.provider.ServiceProviderDocument.class, documentId);
        if (d == null) return null;
        if (d.getDocumentName() != null && !d.getDocumentName().isBlank()) return d.getDocumentName().trim();
        var t = d.getDocumentTypeId() == null ? null : em.find(com.jobhub.entity.provider.DocumentType.class, d.getDocumentTypeId());
        return t == null ? null : t.getName();
    }

    private String skillName(Long providerSkillId) {
        var s = em.find(com.jobhub.entity.provider.ProviderServiceSkill.class, providerSkillId);
        var k = s == null || s.getSkillId() == null ? null : em.find(com.jobhub.entity.provider.ServiceTypeSkill.class, s.getSkillId());
        return k == null ? null : k.getName();
    }

    private String certificateName(Long id) {
        var c = em.find(com.jobhub.entity.provider.ProviderProfessionalCertificate.class, id);
        return c == null ? null : c.getName();
    }

    private String educationName(Long id) {
        var e = em.find(com.jobhub.entity.provider.ProviderEducationQualification.class, id);
        return e == null ? null : e.getQualificationName();
    }

    private String evidenceName(String kind, Long id) {
        if (kind == null || id == null) return null;
        return switch (kind) {
            case "DOCUMENT" -> documentName(id);
            case "CERTIFICATE" -> certificateName(id);
            case "EDUCATION" -> educationName(id);
            case "SKILL" -> skillName(id);
            case "ANSWER" -> {
                var s = em.find(com.jobhub.entity.provider.ProviderCustomFieldSubmission.class, id);
                var f = s == null || s.getFieldId() == null ? null : em.find(com.jobhub.entity.provider.ServiceCustomField.class, s.getFieldId());
                yield f == null ? null : f.getLabel();
            }
            default -> null;
        };
    }

    private String optionName(Long optionId) {
        if (optionId == null) return null;
        var o = em.find(com.jobhub.entity.provider.ServiceOption.class, optionId);
        return o == null ? null : o.getName();
    }

    /** optionIds is a JSON array like "[1,3]"; names joined with " and ". */
    private String optionNames(String optionIds) {
        if (optionIds == null) return null;
        List<String> names = new ArrayList<>();
        for (String part : optionIds.replaceAll("[\\[\\]\\s]", "").split(",")) {
            if (part.isEmpty()) continue;
            try { String n = optionName(Long.parseLong(part)); if (n != null) names.add(n); } catch (NumberFormatException ignored) { }
        }
        if (names.isEmpty()) return null;
        return names.size() == 1 ? names.get(0) : String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
    }

    static String start(String payloadJson) {
        if (payloadJson == null) return null;
        try {
            var node = JSON.readTree(payloadJson).path("startDatetime");
            return node.isTextual() ? LocalDateTime.parse(node.asText()).format(WHEN) : null;
        } catch (Exception e) {
            return null;
        }
    }

    static String money(String currency, BigDecimal amount) {
        String code = currency == null ? "LKR" : currency;
        return amount == null ? code : code + " " + String.format(Locale.ENGLISH, "%,.2f", amount.setScale(2, RoundingMode.HALF_UP));
    }

    private static String words(String status) { return status == null ? "updated" : status.toLowerCase(Locale.ROOT).replace('_', ' '); }
    private static String cap(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
    private static String[] clip(String[] t) {
        return new String[]{t[0].length() > 255 ? t[0].substring(0, 252) + "..." : t[0], t[1].length() > 2000 ? t[1].substring(0, 1997) + "..." : t[1]};
    }
}

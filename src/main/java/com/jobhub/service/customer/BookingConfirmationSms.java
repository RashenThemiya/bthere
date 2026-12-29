package com.jobhub.service.customer;

import com.jobhub.entity.job.Job;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.repository.provider.ServiceOptionRepository;
import com.jobhub.service.auth.TextLkSmsService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One SMS to the customer and one to the provider when a booking is confirmed (paid). Sent after the confirming
 * transaction commits, off the request thread; a failure is logged (without the phone number) and never affects the
 * booking. The texts carry no patient, hospital or address details because an SMS can show on a lock screen.
 */
@Slf4j
@Component
public class BookingConfirmationSms {
    /** Published by BookingRequestService when a booking becomes CONFIRMED. */
    public record Confirmed(Long jobId, Long customerUserId, Long providerUserId) {}

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);

    private final TextLkSmsService sms;
    private final JobRepository jobs;
    private final UserRepository users;
    private final ServiceOptionRepository options;
    private final boolean enabled;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "booking-confirmation-sms");
        t.setDaemon(true);
        return t;
    });

    public BookingConfirmationSms(TextLkSmsService sms, JobRepository jobs, UserRepository users,
                                  ServiceOptionRepository options,
                                  @Value("${booking.sms.confirmation.enabled:true}") boolean enabled) {
        this.sms = sms; this.jobs = jobs; this.users = users; this.options = options; this.enabled = enabled;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onConfirmed(Confirmed event) {
        if (!enabled || event == null || event.jobId() == null) return;
        executor.execute(() -> send(event));
    }

    void send(Confirmed event) {
        Job job;
        try {
            job = jobs.findById(event.jobId()).orElse(null);
        } catch (RuntimeException e) {
            log.warn("Booking confirmation SMS skipped for job {}: {}", event.jobId(), e.getClass().getSimpleName());
            return;
        }
        if (job == null) return;
        String service = job.getServiceOptionId() == null ? null
                : options.findById(job.getServiceOptionId()).map(o -> o.getName()).orElse(null);
        deliver(event.jobId(), "customer", event.customerUserId(), customerText(job, service));
        deliver(event.jobId(), "provider", event.providerUserId(), providerText(job, service));
    }

    private void deliver(Long jobId, String audience, Long userId, String text) {
        if (userId == null) return;
        try {
            String phone = users.findById(userId).map(u -> u.getPhoneNumber()).orElse(null);
            if (phone == null || phone.isBlank()) {
                log.info("Booking confirmation SMS for job {} skipped: {} has no phone number", jobId, audience);
                return;
            }
            sms.send(phone, text);
            log.info("Booking confirmation SMS sent for job {} to {}", jobId, audience);
        } catch (RuntimeException e) {
            // Never log the phone number or the gateway's reply.
            log.warn("Booking confirmation SMS for job {} to {} failed: {}", jobId, audience, e.getClass().getSimpleName());
        }
    }

    static String customerText(Job job, String service) {
        return "BThere: Booking #" + job.getJobId() + " confirmed. " + when(job, service)
                + " Amount paid: " + money(job.getCurrencyCode(), job.getExpectedAmount()) + ". Track it in the BThere app.";
    }

    static String providerText(Job job, String service) {
        return "BThere: New confirmed booking #" + job.getJobId() + ". " + when(job, service)
                + " Your earnings: " + money(job.getCurrencyCode(), job.getProviderEarnings()) + ". Open the BThere app for details.";
    }

    /** "Hospital Caregiver on 31 Dec 2026, 9:00 AM - 1:00 PM (4 h)." in the market's local time, as stored on the job. */
    private static String when(Job job, String service) {
        LocalDateTime start = job.getStartDatetime(), end = job.getExpectedEndDatetime();
        StringBuilder out = new StringBuilder(service == null || service.isBlank() ? "Service" : service.trim());
        if (start == null) return out.append(".").toString();
        out.append(" on ").append(start.format(DATE)).append(", ").append(start.format(TIME));
        if (end != null && end.isAfter(start)) {
            out.append(" - ").append(end.format(TIME));
            if (!end.toLocalDate().equals(start.toLocalDate())) out.append(" ").append(end.format(DATE));
            out.append(" (").append(duration(Duration.between(start, end))).append(")");
        }
        return out.append(".").toString();
    }

    static String duration(Duration d) {
        long minutes = d.toMinutes(), h = minutes / 60, m = minutes % 60;
        if (h == 0) return m + " min";
        return m == 0 ? h + " h" : h + " h " + m + " min";
    }

    private static String money(String currency, BigDecimal amount) {
        String code = currency == null ? "LKR" : currency;
        return amount == null ? code : code + " " + String.format(Locale.ENGLISH, "%,.2f", amount.setScale(2, RoundingMode.HALF_UP));
    }
}

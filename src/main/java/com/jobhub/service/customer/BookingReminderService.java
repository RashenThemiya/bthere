package com.jobhub.service.customer;

import com.jobhub.entity.job.BookingRequest;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.service.engagement.GeneralNoticeWriter;
import com.jobhub.service.engagement.NoticeText;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Time-based booking notices for both sides (push + inbox, no SMS):
 * <ul>
 *   <li>BOOKING_REMINDER_DAY: start −24 h</li>
 *   <li>BOOKING_STARTING_SOON: start −1 h</li>
 *   <li>BOOKING_START_WINDOW_OPEN: start −30 min (start code and live tracking open)</li>
 *   <li>BOOKING_NOT_STARTED_WARNING: start +15 min and auto-cancel −15 min, only while not started and no hold</li>
 *   <li>BOOKING_ENDING_SOON: expected end −15 min, while in progress</li>
 * </ul>
 * Each fires once per booking, side and step (the writer's dedupe key), so several app servers can scan together.
 * A step is only sent inside a 15-minute window after it is due: a step missed during downtime is dropped rather
 * than sent late, and a booking confirmed after a step's time skips that step.
 */
@Slf4j
@Service @RequiredArgsConstructor
public class BookingReminderService {
    static final Duration WINDOW = Duration.ofMinutes(15);
    private final EntityManager em;
    private final GeneralNoticeWriter writer;
    private final NoticeText texts;
    private final AutoCancelRules rules;
    @Value("${booking.reminders.enabled:true}") boolean enabled = true;

    record Step(String type, String code, Instant due) {}

    @Scheduled(fixedDelayString = "${booking.reminders.scan-ms:60000}", initialDelayString = "${booking.reminders.initial-delay-ms:60000}")
    public void scan() {
        if (!enabled) return;
        Instant now = Instant.now();
        for (var market : em.createQuery("select m from Market m", com.jobhub.entity.market.Market.class).getResultList()) {
            ZoneId zone;
            try { zone = ZoneId.of(market.getTimezone().trim()); } catch (RuntimeException e) { continue; }
            LocalDateTime local = LocalDateTime.ofInstant(now, zone);
            List<Job> jobs = em.createQuery("select j from Job j where j.marketId = :m and j.jobStatus in ('CONFIRMED','IN_PROGRESS')"
                            + " and j.startDatetime between :from and :to", Job.class)
                    .setParameter("m", market.getMarketId()).setParameter("from", local.minusDays(2)).setParameter("to", local.plusHours(25))
                    .setMaxResults(2000).getResultList();
            for (Job job : jobs) {
                try { process(job, zone, now); }
                catch (RuntimeException e) { log.warn("Booking {} reminder skipped: {}", job.getJobId(), e.getClass().getSimpleName()); }
            }
        }
    }

    void process(Job job, ZoneId zone, Instant now) {
        var request = em.createQuery("select r from BookingRequest r where r.jobId = :j", BookingRequest.class)
                .setParameter("j", job.getJobId()).getResultStream().findFirst().orElse(null);
        if (request == null) return;
        for (Step step : due(job, request, zone)) {
            if (now.isBefore(step.due()) || !now.isBefore(step.due().plus(WINDOW))) continue;
            send(request.getUserId(), "CUSTOMER", step, request, job);
            var provider = job.getAssignedServiceProviderId() == null ? null : em.find(ServiceProvider.class, job.getAssignedServiceProviderId());
            if (provider != null) send(provider.getUserId(), "PROVIDER", step, request, job);
        }
    }

    List<Step> due(Job job, BookingRequest request, ZoneId zone) {
        var steps = new ArrayList<Step>();
        Instant start = job.getStartDatetime().atZone(zone).toInstant();
        boolean confirmed = "CONFIRMED".equals(job.getJobStatus()) && job.getActualStartDatetime() == null;
        if (confirmed) {
            steps.add(new Step("BOOKING_REMINDER_DAY", "day", start.minus(Duration.ofHours(24))));
            steps.add(new Step("BOOKING_STARTING_SOON", "hour", start.minus(Duration.ofHours(1))));
            steps.add(new Step("BOOKING_START_WINDOW_OPEN", "window", start.minus(Duration.ofMinutes(30))));
            var plan = rules.plan(job, request);
            if (plan != null && plan.hold() == null) {
                steps.add(new Step("BOOKING_NOT_STARTED_WARNING", "late1", start.plus(Duration.ofMinutes(15))));
                Instant last = plan.autoCancelAt().minus(Duration.ofMinutes(15));
                if (last.isAfter(start.plus(Duration.ofMinutes(15)))) steps.add(new Step("BOOKING_NOT_STARTED_WARNING", "late2", last));
            }
        }
        if ("IN_PROGRESS".equals(job.getJobStatus()) && job.getExpectedEndDatetime() != null)
            steps.add(new Step("BOOKING_ENDING_SOON", "end", job.getExpectedEndDatetime().atZone(zone).toInstant().minus(Duration.ofMinutes(15))));
        return steps;
    }

    private void send(Long userId, String audience, Step step, BookingRequest request, Job job) {
        if (userId == null) return;
        Map<String, String> context = Map.of("scope", audience, "status", job.getJobStatus());
        String[] text = texts.general(step.type(), "BOOKING_REQUEST", request.getRequestId(), null, context);
        // The key includes the start time, so a rescheduled booking gets its reminders again.
        String key = "reminder:" + step.code() + ":" + job.getJobId() + ":" + job.getStartDatetime();
        writer.write(userId, audience, step.type(), text[0], text[1], "BOOKING_REQUEST", request.getRequestId(), key, context);
    }
}

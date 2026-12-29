package com.jobhub.service.customer;

import com.jobhub.entity.job.BookingRequest;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.provider.ServiceOption;
import com.jobhub.service.engagement.GeneralNoticeWriter;
import com.jobhub.service.engagement.NoticeText;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BookingReminderServiceTest {
    private final ZoneId zone = ZoneId.of("Asia/Colombo");
    private final AutoCancelRules rules = mock(AutoCancelRules.class);
    private final EntityManager em = mock(EntityManager.class);
    private final BookingReminderService service = new BookingReminderService(em, mock(GeneralNoticeWriter.class), new NoticeText(em), rules);

    private Job job(String status) {
        var j = new Job();
        j.setJobId(5L); j.setJobStatus(status); j.setServiceOptionId(1L);
        j.setStartDatetime(LocalDateTime.of(2027, 1, 10, 9, 0)); j.setExpectedEndDatetime(LocalDateTime.of(2027, 1, 10, 13, 0));
        return j;
    }

    @Test
    void confirmedBookingGetsDayHourWindowAndTwoLateWarnings() {
        var j = job("CONFIRMED");
        Instant start = j.getStartDatetime().atZone(zone).toInstant();
        when(rules.plan(any(), any())).thenReturn(new AutoCancelRules.Plan(start.plus(Duration.ofMinutes(60)), "R", null, 60));
        var steps = service.due(j, new BookingRequest(), zone);
        assertThat(steps).extracting(BookingReminderService.Step::code).containsExactly("day", "hour", "window", "late1", "late2");
        assertThat(steps.get(1).due()).isEqualTo(start.minus(Duration.ofHours(1)));
        assertThat(steps.get(4).due()).isEqualTo(start.plus(Duration.ofMinutes(45)));
    }

    @Test
    void noLateWarningWhenProviderArrivedAndEndingSoonWhileInProgress() {
        var j = job("CONFIRMED");
        when(rules.plan(any(), any())).thenReturn(new AutoCancelRules.Plan(Instant.now(), "R", "PROVIDER_ARRIVED", 60));
        assertThat(service.due(j, new BookingRequest(), zone)).extracting(BookingReminderService.Step::code).containsExactly("day", "hour", "window");
        var steps = service.due(job("IN_PROGRESS"), new BookingRequest(), zone);
        assertThat(steps).extracting(BookingReminderService.Step::code).containsExactly("end");
    }

    @Test
    void textNamesServiceAndTime() {
        var r = new BookingRequest(); r.setJobId(5L);
        var o = new ServiceOption(); o.setName("Hospital Caregiver");
        when(em.find(BookingRequest.class, 3L)).thenReturn(r);
        when(em.find(Job.class, 5L)).thenReturn(job("CONFIRMED"));
        when(em.find(ServiceOption.class, 1L)).thenReturn(o);
        var t = new NoticeText(em).general("BOOKING_STARTING_SOON", "BOOKING_REQUEST", 3L, null, Map.of("scope", "CUSTOMER"));
        assertThat(t[0]).isEqualTo("Hospital Caregiver booking starts at 9:00 AM");
        t = new NoticeText(em).general("BOOKING_NOT_STARTED_WARNING", "BOOKING_REQUEST", 3L, null, Map.of("scope", "PROVIDER"));
        assertThat(t[1]).contains("10:00 AM");
    }
}

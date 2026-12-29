package com.jobhub.service.customer;

import com.jobhub.entity.auth.User;
import com.jobhub.entity.job.Job;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.repository.provider.ServiceOptionRepository;
import com.jobhub.service.auth.TextLkSmsService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class BookingConfirmationSmsTest {
    private final TextLkSmsService sms = mock(TextLkSmsService.class);
    private final JobRepository jobs = mock(JobRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ServiceOptionRepository options = mock(ServiceOptionRepository.class);

    private Job job() {
        Job j = new Job();
        j.setJobId(1234L); j.setCurrencyCode("LKR"); j.setServiceOptionId(1L);
        j.setStartDatetime(LocalDateTime.of(2026, 12, 31, 9, 0));
        j.setExpectedEndDatetime(LocalDateTime.of(2026, 12, 31, 13, 0));
        j.setExpectedAmount(new BigDecimal("25.00")); j.setProviderEarnings(new BigDecimal("22.50"));
        return j;
    }

    private static User user(String phone) { User u = new User(); u.setPhoneNumber(phone); return u; }

    @Test
    void sendsTheCustomerAndProviderTextsWithAmountDateTimeAndDuration() {
        var option = new com.jobhub.entity.provider.ServiceOption(); option.setName("Hospital Caregiver");
        when(jobs.findById(1234L)).thenReturn(Optional.of(job()));
        when(options.findById(1L)).thenReturn(Optional.of(option));
        when(users.findById(5L)).thenReturn(Optional.of(user("+94770000001")));
        when(users.findById(9L)).thenReturn(Optional.of(user("+94770000002")));

        new BookingConfirmationSms(sms, jobs, users, options, true).send(new BookingConfirmationSms.Confirmed(1234L, 5L, 9L));

        verify(sms).send("+94770000001", "BThere: Booking #1234 confirmed. Hospital Caregiver on 31 Dec 2026, 9:00 AM - 1:00 PM (4 h)."
                + " Amount paid: LKR 25.00. Track it in the BThere app.");
        verify(sms).send("+94770000002", "BThere: New confirmed booking #1234. Hospital Caregiver on 31 Dec 2026, 9:00 AM - 1:00 PM (4 h)."
                + " Your earnings: LKR 22.50. Open the BThere app for details.");
    }

    @Test
    void oneFailedOrMissingPhoneDoesNotStopTheOtherSms() {
        when(jobs.findById(1234L)).thenReturn(Optional.of(job()));
        when(options.findById(1L)).thenReturn(Optional.empty());
        when(users.findById(5L)).thenReturn(Optional.of(user(null)));
        when(users.findById(9L)).thenReturn(Optional.of(user("+94770000002")));
        doThrow(new IllegalStateException("gateway")).when(sms).send(eq("+94770000002"), anyString());

        new BookingConfirmationSms(sms, jobs, users, options, true).send(new BookingConfirmationSms.Confirmed(1234L, 5L, 9L));
        verify(sms, times(1)).send(anyString(), anyString());
    }

    @Test
    void overnightBookingShowsEndDateAndDurationFormats() {
        Job j = job(); j.setExpectedEndDatetime(LocalDateTime.of(2027, 1, 1, 10, 30));
        assertThat(BookingConfirmationSms.customerText(j, "Hospital Caregiver"))
                .contains("31 Dec 2026, 9:00 AM - 10:30 AM 1 Jan 2027 (25 h 30 min)");
        assertThat(BookingConfirmationSms.duration(Duration.ofMinutes(45))).isEqualTo("45 min");
    }

    @Test
    void disabledSendsNothing() {
        new BookingConfirmationSms(sms, jobs, users, options, false).onConfirmed(new BookingConfirmationSms.Confirmed(1L, 5L, 9L));
        verifyNoInteractions(sms, jobs);
    }
}

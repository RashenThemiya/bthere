package com.jobhub.service.customer;

import com.jobhub.entity.job.BookingDispatchEvent;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.job.JobProviderAssignment;
import com.jobhub.repository.job.BookingDispatchEventRepository;
import com.jobhub.repository.job.JobRepository;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ProviderBookingListPersistenceTest {

    @Test
    void listsPrimaryAndActiveTeamBookingsByScopeWithKeysetPagingAndExcludesRemovedMembers() {
        try (var factory = new Configuration().addAnnotatedClass(Job.class).addAnnotatedClass(JobProviderAssignment.class)
                .addAnnotatedClass(BookingDispatchEvent.class).addAnnotatedClass(com.jobhub.entity.job.BookingRequest.class)
                .setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
             var em = factory.createEntityManager()) {
            em.getTransaction().begin();
            long me = 5L;
            Job primaryConfirmed = job(em, me, "CONFIRMED");
            Job primaryUnpaid = job(em, me, "AWAITING_PAYMENT");
            Job teamInProgress = job(em, 99L, "IN_PROGRESS");
            team(em, teamInProgress, me, "ASSIGNED");
            Job removedTeam = job(em, 99L, "CONFIRMED");
            team(em, removedTeam, me, "REMOVED");
            Job declinedTeam = job(em, 99L, "NO_SHOW_REVIEW");
            team(em, declinedTeam, me, "DECLINED");
            Job otherProvider = job(em, 77L, "CONFIRMED");
            Job completed = job(em, me, "COMPLETED");
            Job cancelled = job(em, me, "CANCELLED");
            event(em, 9L); event(em, 9L); BookingDispatchEvent last = event(em, 9L); event(em, 10L);
            em.flush(); em.clear();

            var jobs = new JpaRepositoryFactory(em).getRepository(JobRepository.class);
            var events = new JpaRepositoryFactory(em).getRepository(BookingDispatchEventRepository.class);
            var inactive = RatingService.INACTIVE_ASSIGNMENTS;

            assertThat(jobs.findProviderBookings(me, ProviderBookingListService.ACTIVE, inactive, Long.MAX_VALUE,
                    PageRequest.of(0, 50))).extracting(Job::getJobId)
                    .containsExactly(teamInProgress.getJobId(), primaryUnpaid.getJobId(), primaryConfirmed.getJobId());
            assertThat(jobs.findProviderBookings(me, ProviderBookingListService.HISTORY, inactive, Long.MAX_VALUE,
                    PageRequest.of(0, 50))).extracting(Job::getJobId)
                    .containsExactly(cancelled.getJobId(), completed.getJobId());

            // Keyset page 2 continues strictly below the last jobId of page 1.
            var first = jobs.findProviderBookings(me, ProviderBookingListService.ACTIVE, inactive, Long.MAX_VALUE,
                    PageRequest.of(0, 2));
            assertThat(first).extracting(Job::getJobId).containsExactly(teamInProgress.getJobId(), primaryUnpaid.getJobId());
            assertThat(jobs.findProviderBookings(me, ProviderBookingListService.ACTIVE, inactive,
                    first.get(1).getJobId(), PageRequest.of(0, 2))).extracting(Job::getJobId)
                    .containsExactly(primaryConfirmed.getJobId());

            assertThat(jobs.providerCanView(teamInProgress.getJobId(), me, inactive)).isTrue();
            assertThat(jobs.providerCanView(primaryConfirmed.getJobId(), me, inactive)).isTrue();
            assertThat(jobs.providerCanView(removedTeam.getJobId(), me, inactive)).isFalse();
            assertThat(jobs.providerCanView(declinedTeam.getJobId(), me, inactive)).isFalse();
            assertThat(jobs.providerCanView(otherProvider.getJobId(), me, inactive)).isFalse();

            assertThat(events.findTopByUserIdOrderByEventIdDesc(9L)).get()
                    .extracting(BookingDispatchEvent::getEventId).isEqualTo(last.getEventId());
            assertThat(events.findTopByUserIdOrderByEventIdDesc(11L)).isEmpty();
            em.getTransaction().rollback();
        }
    }

    @Test
    void scheduledDateRangeAppliesBeforePagingAndHospitalAnswersLoadInOneQuery() {
        try (var factory = new Configuration().addAnnotatedClass(Job.class).addAnnotatedClass(JobProviderAssignment.class)
                .addAnnotatedClass(com.jobhub.entity.job.JobCustomFieldAnswer.class).addAnnotatedClass(com.jobhub.entity.job.BookingRequest.class)
                .setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
             var em = factory.createEntityManager()) {
            em.getTransaction().begin();
            long me = 5L;
            var day = java.time.LocalDate.of(2026, 12, 1);
            Job startOfDay = job(em, me, "CONFIRMED", day.atStartOfDay());
            Job previousDayLate = job(em, me, "CONFIRMED", day.minusDays(1).atTime(23, 59, 59));
            Job lateSameDay = job(em, me, "COMPLETED", day.atTime(23, 59, 59));
            Job nextMidnight = job(em, me, "CONFIRMED", day.plusDays(1).atStartOfDay());
            Job teamSameDay = job(em, 99L, "IN_PROGRESS", day.atTime(10, 0));
            team(em, teamSameDay, me, "ASSIGNED");
            Job otherSameDay = job(em, 77L, "CONFIRMED", day.atTime(11, 0));
            Job noStart = job(em, me, "CONFIRMED", null);
            answer(em, startOfDay, "CG_HOSPITAL_NAME", "\"Colombo General Hospital\"");
            answer(em, startOfDay, "CG_WARD", "\"Ward 7\"");
            answer(em, otherSameDay, "CG_HOSPITAL_NAME", "\"Other\"");
            em.flush(); em.clear();

            var jobs = new JpaRepositoryFactory(em).getRepository(JobRepository.class);
            var answers = new JpaRepositoryFactory(em).getRepository(com.jobhub.repository.job.JobCustomFieldAnswerRepository.class);
            var inactive = RatingService.INACTIVE_ASSIGNMENTS;
            var from = day.atStartOfDay();
            var to = day.plusDays(1).atStartOfDay();

            assertThat(jobs.findProviderBookingsStartingBetween(me, ProviderBookingListService.ALL, inactive, Long.MAX_VALUE,
                    from, to, PageRequest.of(0, 50))).extracting(Job::getJobId)
                    .containsExactly(teamSameDay.getJobId(), lateSameDay.getJobId(), startOfDay.getJobId());
            var first = jobs.findProviderBookingsStartingBetween(me, ProviderBookingListService.ALL, inactive, Long.MAX_VALUE,
                    from, to, PageRequest.of(0, 1));
            assertThat(first).extracting(Job::getJobId).containsExactly(teamSameDay.getJobId());
            assertThat(jobs.findProviderBookingsStartingBetween(me, ProviderBookingListService.ALL, inactive,
                    first.get(0).getJobId(), from, to, PageRequest.of(0, 5))).extracting(Job::getJobId)
                    .containsExactly(lateSameDay.getJobId(), startOfDay.getJobId());
            assertThat(jobs.findProviderBookingsStartingBetween(me, ProviderBookingListService.ACTIVE, inactive, Long.MAX_VALUE,
                    from, to, PageRequest.of(0, 50))).extracting(Job::getJobId)
                    .containsExactly(teamSameDay.getJobId(), startOfDay.getJobId());

            assertThat(answers.findAllByJobIdInAndFieldCode(
                    java.util.List.of(startOfDay.getJobId(), lateSameDay.getJobId()), "CG_HOSPITAL_NAME"))
                    .extracting(com.jobhub.entity.job.JobCustomFieldAnswer::getValueJson)
                    .containsExactly("\"Colombo General Hospital\"");
            assertThat(previousDayLate.getJobId()).isNotNull();
            assertThat(nextMidnight.getJobId()).isNotNull();
            assertThat(noStart.getJobId()).isNotNull();
            em.getTransaction().rollback();
        }
    }

    private static Job job(jakarta.persistence.EntityManager em, Long assignedProviderId, String status,
                           java.time.LocalDateTime start) {
        Job job = new Job();
        job.setAssignedServiceProviderId(assignedProviderId);
        job.setJobStatus(status);
        job.setStartDatetime(start);
        em.persist(job);
        return job;
    }

    private static void answer(jakarta.persistence.EntityManager em, Job job, String code, String json) {
        var a = new com.jobhub.entity.job.JobCustomFieldAnswer();
        a.setJobId(job.getJobId());
        a.setFieldId(code.hashCode() & 0xffffL);
        a.setFieldCode(code);
        a.setValueJson(json);
        em.persist(a);
    }

    private static Job job(jakarta.persistence.EntityManager em, Long assignedProviderId, String status) {
        Job job = new Job();
        job.setAssignedServiceProviderId(assignedProviderId);
        job.setJobStatus(status);
        em.persist(job);
        return job;
    }

    private static void team(jakarta.persistence.EntityManager em, Job job, Long providerId, String status) {
        JobProviderAssignment a = new JobProviderAssignment();
        a.setJobId(job.getJobId());
        a.setServiceProviderId(providerId);
        a.setStatus(status);
        em.persist(a);
    }

    private static BookingDispatchEvent event(jakarta.persistence.EntityManager em, Long userId) {
        BookingDispatchEvent e = new BookingDispatchEvent();
        e.setUserId(userId);
        e.setEventType("BOOKING_CONFIRMED");
        e.setCreatedAt(Instant.now());
        em.persist(e);
        return e;
    }
}

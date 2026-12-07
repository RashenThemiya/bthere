package com.jobhub.service.provider;

import com.jobhub.entity.auth.*;
import com.jobhub.entity.customer.Customer;
import com.jobhub.entity.finance.GatewayIntent;
import com.jobhub.entity.finance.PaymentInstrument;
import com.jobhub.entity.finance.Wallet;
import com.jobhub.entity.job.*;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.repository.job.JobRepository;
import jakarta.persistence.EntityManager;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs JobRepository.countCompletedForProvider (the provider profile completedBookings) on H2. */
class ProviderCompletedBookingsCountTest {
    org.hibernate.SessionFactory factory;
    EntityManager em;
    JobRepository jobs;

    @BeforeEach
    void setUp() {
        Configuration c = new Configuration();
        for (Class<?> type : List.of(User.class, UserDevice.class, VerificationToken.class, LoginHistory.class,
                Customer.class, ServiceProvider.class, Job.class, JobProviderAssignment.class, BookingRequest.class,
                Wallet.class, GatewayIntent.class, NoShowClaim.class, ProviderPenalty.class, PaymentInstrument.class)) {
            c.addAnnotatedClass(type);
        }
        factory = c.setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";NON_KEYWORDS=USER,VALUE")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
        em = factory.createEntityManager();
        em.getTransaction().begin();
        jobs = new JpaRepositoryFactory(em).getRepository(JobRepository.class);
    }

    @AfterEach
    void tearDown() {
        if (em.getTransaction().isActive()) em.getTransaction().rollback();
        em.close();
        factory.close();
    }

    private <T> T persist(T entity) {
        em.persist(entity);
        em.flush();
        return entity;
    }

    private Job job(String status, Long assignedProviderId) {
        Job j = new Job();
        j.setJobStatus(status);
        j.setAssignedServiceProviderId(assignedProviderId);
        return persist(j);
    }

    private void team(Job job, Long providerId, String status) {
        JobProviderAssignment a = new JobProviderAssignment();
        a.setJobId(job.getJobId());
        a.setServiceProviderId(providerId);
        a.setStatus(status);
        persist(a);
    }

    private void request(Job job, Long extendsJobId) {
        BookingRequest r = new BookingRequest();
        r.setUserId(1L);
        r.setStatus(job.getJobStatus());
        r.setJobId(job.getJobId());
        r.setExtendsJobId(extendsJobId);
        persist(r);
    }

    @Test
    void countsCompletedPrimaryAndTeamJobsOnceWithoutExtensions() {
        ServiceProvider me = new ServiceProvider(); me.setUserId(2L); persist(me);
        ServiceProvider other = new ServiceProvider(); other.setUserId(3L); persist(other);
        Long p = me.getServiceProviderId(), q = other.getServiceProviderId();

        Job primary = job("COMPLETED", p);                                  // counted
        request(primary, null);
        Job asTeam = job("COMPLETED", q); team(asTeam, p, "ACCEPTED");      // counted
        Job removed = job("COMPLETED", q); team(removed, p, "REMOVED");     // not: removed from the team
        job("CANCELLED", p);                                                // not: cancelled
        job("AWAITING_COMPLETION_CONFIRMATION", p);                         // not: waiting for the customer
        job("NO_SHOW_REVIEW", p);                                           // not: under review
        Job extension = job("COMPLETED", p);                                // not: part of the primary booking
        request(extension, primary.getJobId());
        Job both = job("COMPLETED", p); team(both, p, "ACCEPTED");          // counted once
        job("COMPLETED", q);                                                // not: someone else's

        assertThat(jobs.countCompletedForProvider(p, ProviderProfileService.INACTIVE_ASSIGNMENTS)).isEqualTo(3);
        assertThat(jobs.countCompletedForProvider(q, ProviderProfileService.INACTIVE_ASSIGNMENTS)).isEqualTo(3);
    }

    @Test
    void zeroWhenNothingCompleted() {
        ServiceProvider me = new ServiceProvider(); me.setUserId(2L); persist(me);
        job("IN_PROGRESS", me.getServiceProviderId());
        assertThat(jobs.countCompletedForProvider(me.getServiceProviderId(), ProviderProfileService.INACTIVE_ASSIGNMENTS)).isZero();
    }
}

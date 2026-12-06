package com.jobhub.service.customer;

import com.jobhub.entity.job.JobCancellation;
import com.jobhub.entity.job.ProviderPenalty;
import com.jobhub.repository.job.JobCancellationRepository;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ProviderCancellationCountPersistenceTest {
    @Test
    void providerCancellationsAndPenalisedAutoCancelsCountButWaivedOnesAndOtherProvidersDoNot() {
        try (var factory = new Configuration().addAnnotatedClass(JobCancellation.class).addAnnotatedClass(ProviderPenalty.class)
                .setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
             var em = factory.createEntityManager()) {
            em.getTransaction().begin();
            cancellation(em, 1L, "PROVIDER", 9L, null, false);              // counts
            cancellation(em, 2L, "PROVIDER", 9L, null, true);               // waived
            cancellation(em, 3L, "PROVIDER", 10L, null, false);             // another provider
            cancellation(em, 4L, "CUSTOMER", 5L, null, false);              // customer
            cancellation(em, 5L, "SYSTEM", null, penalty(em, 5L, 9L), false);  // no-show penalty: counts
            cancellation(em, 6L, "SYSTEM", null, null, false);              // plain auto-cancel
            cancellation(em, 7L, "SYSTEM", null, penalty(em, 7L, 10L), false); // another provider's no-show
            cancellation(em, 8L, "SYSTEM", null, penalty(em, 8L, 9L), true);   // waived no-show
            em.flush(); em.clear();

            var repository = new JpaRepositoryFactory(em).getRepository(JobCancellationRepository.class);
            assertThat(repository.countProviderCancellationsSince(9L, LocalDateTime.now().minusDays(30))).isEqualTo(2);
            assertThat(repository.countProviderCancellationsSince(9L, LocalDateTime.now().plusMinutes(1))).isZero();
            em.getTransaction().rollback();
        }
    }

    private static Long penalty(jakarta.persistence.EntityManager em, Long jobId, Long providerUserId) {
        var p = new ProviderPenalty();
        p.setJobId(jobId); p.setServiceProviderId(providerUserId + 100); p.setProviderUserId(providerUserId);
        p.setCustomerUserId(5L); p.setCurrencyCode("LKR"); p.setPenaltyAmount(new BigDecimal("500.00"));
        p.setCustomerShareAmount(BigDecimal.ZERO); p.setStatus("OUTSTANDING");
        em.persist(p);
        return p.getPenaltyId();
    }

    private static void cancellation(jakarta.persistence.EntityManager em, Long jobId, String by, Long byUserId,
                                     Long penaltyId, boolean waived) {
        var c = new JobCancellation();
        c.setJobId(jobId); c.setCancelledBy(by); c.setCancelledByUserId(byUserId); c.setPenaltyId(penaltyId);
        c.setPenaltyWaived(waived);
        em.persist(c);
    }
}

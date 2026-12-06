package com.jobhub.service.customer;

import com.jobhub.entity.job.BookingRequest;
import com.jobhub.repository.job.BookingRequestRepository;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class BookingExtensionPersistenceTest {
    @Test
    void extensionQueriesFindOnlyExtensionRequestsInTheGivenStatuses() {
        try (var factory = new Configuration().addAnnotatedClass(BookingRequest.class)
                .addAnnotatedClass(com.jobhub.entity.job.BookingOffer.class)
                .setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
             var em = factory.createEntityManager()) {
            em.getTransaction().begin();
            var plain = request(em, null, "CONFIRMED");
            var confirmed = request(em, 70L, "CONFIRMED");
            var matching = request(em, 70L, "MATCHING");
            var unmatched = request(em, 70L, "UNMATCHED");
            var other = request(em, 80L, "CONFIRMED");
            em.flush(); em.clear();

            var repository = new JpaRepositoryFactory(em).getRepository(BookingRequestRepository.class);
            assertThat(repository.findExtensionIdsByStatusIn(Set.of("MATCHING", "CONFIRMED")))
                    .containsExactly(confirmed.getRequestId(), matching.getRequestId(), other.getRequestId())
                    .doesNotContain(plain.getRequestId(), unmatched.getRequestId());
            assertThat(repository.findAllByExtendsJobIdOrderByRequestIdAsc(70L)).extracting(BookingRequest::getRequestId)
                    .containsExactly(confirmed.getRequestId(), matching.getRequestId(), unmatched.getRequestId());
            em.getTransaction().rollback();
        }
    }

    private static BookingRequest request(jakarta.persistence.EntityManager em, Long extendsJobId, String status) {
        var r = new BookingRequest(); r.setUserId(5L); r.setIdempotencyKey(UUID.randomUUID().toString());
        r.setStatus(status); r.setExtendsJobId(extendsJobId);
        em.persist(r);
        return r;
    }
}

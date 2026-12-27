package com.jobhub.service.finance;

import com.jobhub.entity.finance.CardRegistration;
import com.jobhub.repository.finance.CardRegistrationRepository;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class CardRegistrationPersistenceTest {
    @Test void repositoryQueriesWorkAndKeyIsUniquePerUser() {
        try (var factory = new Configuration().addAnnotatedClass(CardRegistration.class)
                .setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory(); var em = factory.createEntityManager()) {
            em.getTransaction().begin();
            var a = row(5L, "k-1", "tx-a", Instant.now().minusSeconds(60)); em.persist(a);
            var b = row(5L, null, "tx-b", Instant.now().plusSeconds(600)); em.persist(b);
            var c = row(6L, "k-1", "tx-c", Instant.now().plusSeconds(600)); em.persist(c);
            em.flush(); em.clear();
            var repo = new JpaRepositoryFactory(em).getRepository(CardRegistrationRepository.class);
            assertThat(repo.findByUserIdAndIdempotencyKey(5L, "k-1")).get().extracting(CardRegistration::getRegistrationId).isEqualTo(a.getRegistrationId());
            assertThat(repo.findFirstByUserIdAndStatusAndExpiresAtAfterOrderByRegistrationIdDesc(5L, "PENDING", Instant.now()))
                    .get().extracting(CardRegistration::getRegistrationId).isEqualTo(b.getRegistrationId());
            assertThat(repo.findByGenieTransactionId("tx-c")).isPresent();
            assertThat(repo.findByRegistrationIdAndUserId(c.getRegistrationId(), 5L)).isEmpty();
            assertThat(repo.expiredIds(Instant.now(), PageRequest.of(0, 10))).containsExactly(a.getRegistrationId());
            assertThat(repo.lockById(b.getRegistrationId())).isPresent();
            var clash = row(5L, "k-1", "tx-d", Instant.now());
            assertThatThrownBy(() -> { em.persist(clash); em.flush(); }).isInstanceOf(jakarta.persistence.PersistenceException.class);
            em.getTransaction().rollback();
        }
    }

    @Test void migrationV023RunsOnMySqlMode() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL")) {
            ScriptUtils.executeSqlScript(db, new FileSystemResource("src/main/resources/db/migration/V023__card_registration.sql"));
            assertThat(db.getMetaData().getColumns(null, null, "CARD_REGISTRATION", "KNOWN_CARD_IDS").next()).isTrue();
        }
    }

    static CardRegistration row(Long user, String key, String tx, Instant expires) {
        var r = new CardRegistration();
        r.setUserId(user); r.setIdempotencyKey(key); r.setGenieTransactionId(tx); r.setLocalId("CARD-" + UUID.randomUUID());
        r.setFundingMode("GENIE"); r.setStatus("PENDING"); r.setExpiresAt(expires);
        return r;
    }
}

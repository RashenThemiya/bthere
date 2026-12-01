package com.jobhub.service.finance;

import com.jobhub.entity.finance.Bank;
import com.jobhub.entity.finance.BankAccountDetail;
import com.jobhub.entity.finance.BankBranch;
import com.jobhub.entity.finance.PaymentInstrument;
import com.jobhub.repository.finance.BankAccountDetailRepository;
import com.jobhub.repository.finance.BankBranchRepository;
import jakarta.persistence.EntityManager;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class BankAccountPersistenceTest {

    @Test
    void duplicateCheckQueueAndBranchCountsRunOnTheRealSchema() {
        try (var factory = new Configuration().addAnnotatedClass(PaymentInstrument.class).addAnnotatedClass(BankAccountDetail.class)
                .addAnnotatedClass(Bank.class).addAnnotatedClass(BankBranch.class)
                .setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
             var em = factory.createEntityManager()) {
            em.getTransaction().begin();
            var bank = new Bank(); bank.setCountryCode("LK"); bank.setCode("7056"); bank.setName("Commercial Bank of Ceylon");
            bank.setStatus("ACTIVE"); bank.setAccountNumberMinLength(6); bank.setAccountNumberMaxLength(20);
            em.persist(bank);
            branch(em, bank, "012", "ACTIVE"); branch(em, bank, "013", "ACTIVE"); branch(em, bank, "014", "DISABLED");
            var mine = account(em, 25L, "PENDING_VERIFICATION", "fp-1", Instant.parse("2026-12-02T03:00:00Z"));
            var otherPending = account(em, 26L, "PENDING_VERIFICATION", "fp-2", Instant.parse("2026-12-02T01:00:00Z"));
            account(em, 27L, "REJECTED", "fp-3", Instant.parse("2026-12-01T01:00:00Z"));
            account(em, 28L, "VERIFIED", "fp-4", Instant.parse("2026-12-01T02:00:00Z"));
            em.flush(); em.clear();

            var details = new JpaRepositoryFactory(em).getRepository(BankAccountDetailRepository.class);
            var branches = new JpaRepositoryFactory(em).getRepository(BankBranchRepository.class);
            var active = Set.of("PENDING_VERIFICATION", "VERIFIED");

            assertThat(details.existsForOtherUser("fp-2", 25L, active)).isTrue();
            assertThat(details.existsForOtherUser("fp-1", 25L, active)).isFalse();     // own registration
            assertThat(details.existsForOtherUser("fp-3", 25L, active)).isFalse();     // rejected does not block
            assertThat(details.existsForOtherUser("fp-2", 25L, Set.of("VERIFIED"))).isFalse();

            var queue = details.findAllByInstrumentStatus("PENDING_VERIFICATION", PageRequest.of(0, 1));
            assertThat(queue.getTotalElements()).isEqualTo(2);
            assertThat(queue.getContent()).extracting(BankAccountDetail::getMethodId).containsExactly(otherPending.getMethodId());
            assertThat(details.findAllByInstrumentStatus("PENDING_VERIFICATION", PageRequest.of(1, 1)).getContent())
                    .extracting(BankAccountDetail::getMethodId).containsExactly(mine.getMethodId());

            List<Object[]> counts = branches.countActiveByBank(List.of(bank.getBankId(), 999L));
            assertThat(counts).hasSize(1);
            assertThat(counts.get(0)[0]).isEqualTo(bank.getBankId());
            assertThat(((Number) counts.get(0)[1]).longValue()).isEqualTo(2L);
            em.getTransaction().rollback();
        }
    }

    private static void branch(EntityManager em, Bank bank, String code, String status) {
        var b = new BankBranch(); b.setBankId(bank.getBankId()); b.setCode(code); b.setName("Branch " + code); b.setStatus(status);
        em.persist(b);
    }

    private static PaymentInstrument account(EntityManager em, Long userId, String status, String fingerprint, Instant submitted) {
        var m = new PaymentInstrument(); m.setUserId(userId); m.setProvider("BANK_TRANSFER"); m.setType("BANK_ACCOUNT");
        m.setStatus(status); m.setDisplayLabel("Bank •••• 1234");
        em.persist(m);
        var d = new BankAccountDetail(); d.setMethodId(m.getMethodId()); d.setMarketId(1L); d.setCountryCode("LK");
        d.setCurrencyCode("LKR"); d.setBankId(1L); d.setAccountHolderName("Name"); d.setAccountNumberCiphertext("v1:x");
        d.setAccountNumberLast4("1234"); d.setAccountNumberFingerprint(fingerprint); d.setSubmittedAt(submitted);
        em.persist(d);
        return m;
    }
}

package com.jobhub.service.account;

import com.jobhub.entity.account.AccountDeletionRequest;
import com.jobhub.entity.auth.User;
import com.jobhub.repository.account.AccountDeletionQueries;
import com.jobhub.repository.account.AccountDeletionRequestRepository;
import com.jobhub.repository.auth.UserAuthProviderRepository;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.auth.UserSessionRepository;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.repository.finance.PaymentInstrumentRepository;
import com.jobhub.repository.provider.ProviderPersonalAddressRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.service.finance.BankAccountService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AccountDeletionConcurrencyTest {
    @Test
    void cancellingWhileWorkerStartsDoesNotDeadlockOrDeleteTheCancelledAccount() throws Exception {
        String mysql = System.getenv("AUTOSCALING_TEST_MYSQL_URL");
        // The test creates and drops tables. It must never target an application database.
        if (mysql != null && !mysql.matches("jdbc:mysql://(localhost|127\\.0\\.0\\.1):[0-9]+/carehub_test(?:\\?.*)?")) {
            throw new IllegalArgumentException("Use only a disposable local MySQL database named carehub_test");
        }
        var config = new Configuration().setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.driver_class", mysql == null ? "org.h2.Driver" : "com.mysql.cj.jdbc.Driver")
                .setProperty("hibernate.connection.url", mysql == null
                        ? "jdbc:h2:mem:" + UUID.randomUUID() + ";LOCK_TIMEOUT=10000" : mysql)
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .setProperty("hibernate.globally_quoted_identifiers", "true")
                .addAnnotatedClass(User.class).addAnnotatedClass(AccountDeletionRequest.class);
        if (mysql != null) {
            config.setProperty("hibernate.connection.username", System.getenv("AUTOSCALING_TEST_MYSQL_USER"));
            config.setProperty("hibernate.connection.password", System.getenv("AUTOSCALING_TEST_MYSQL_PASSWORD"));
        }
        try (var factory = config.buildSessionFactory()) {
            Long userId;
            Long requestId;
            try (var em = factory.createEntityManager()) {
                em.getTransaction().begin();
                var user = new User();
                user.setUsername("deletion-race");
                user.setStatus("ACTIVE");
                em.persist(user);
                userId = user.getUserId();
                var request = new AccountDeletionRequest();
                request.setUserId(userId);
                request.setStatus("PENDING");
                request.setRequestedAt(LocalDateTime.now().minusDays(8));
                request.setScheduledFor(LocalDateTime.now().minusMinutes(1));
                em.persist(request);
                requestId = request.getRequestId();
                em.getTransaction().commit();
            }
            var cancelHasUserLock = new CountDownLatch(1);
            var workerAttemptingUserLock = new CountDownLatch(1);
            var pool = Executors.newFixedThreadPool(2);
            try {
                var cancel = pool.submit(() -> {
                    try (var em = factory.createEntityManager()) {
                        em.getTransaction().begin();
                        var queries = mock(AccountDeletionQueries.class);
                        when(queries.lockUser(userId)).thenAnswer(call -> {
                            var locked = em.find(User.class, userId, LockModeType.PESSIMISTIC_WRITE);
                            cancelHasUserLock.countDown();
                            if (!workerAttemptingUserLock.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("worker did not start");
                            return locked;
                        });
                        service(em, queries).cancel(userId);
                        em.getTransaction().commit();
                    }
                    return null;
                });
                var worker = pool.submit(() -> {
                    if (!cancelHasUserLock.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("cancel did not start");
                    try (var em = factory.createEntityManager()) {
                        em.getTransaction().begin();
                        var queries = mock(AccountDeletionQueries.class);
                        when(queries.lockUser(userId)).thenAnswer(call -> {
                            workerAttemptingUserLock.countDown();
                            return em.find(User.class, userId, LockModeType.PESSIMISTIC_WRITE);
                        });
                        service(em, queries).processDue(requestId, userId);
                        em.getTransaction().commit();
                    }
                    return null;
                });
                cancel.get(30, TimeUnit.SECONDS);
                worker.get(30, TimeUnit.SECONDS);
            } finally {
                workerAttemptingUserLock.countDown();
                pool.shutdownNow();
            }
            try (var em = factory.createEntityManager()) {
                assertThat(em.find(AccountDeletionRequest.class, requestId).getStatus()).isEqualTo("CANCELLED");
                assertThat(em.find(User.class, userId).getStatus()).isEqualTo("ACTIVE");
            }
        }
    }

    private AccountDeletionService service(EntityManager em, AccountDeletionQueries queries) {
        var requests = new JpaRepositoryFactory(em).getRepository(AccountDeletionRequestRepository.class);
        return new AccountDeletionService(requests, queries, mock(UserRepository.class), mock(UserAuthProviderRepository.class),
                mock(UserSessionRepository.class), mock(CustomerRepository.class), mock(ServiceProviderRepository.class),
                mock(ProviderPersonalAddressRepository.class), mock(PaymentInstrumentRepository.class),
                mock(BankAccountService.class), mock(Reauthentication.class));
    }
}

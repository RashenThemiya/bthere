package com.jobhub.service.customer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.entity.job.*;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.exception.ConflictException;
import com.jobhub.repository.job.*;
import jakarta.persistence.EntityManager;
import org.hibernate.cfg.Configuration;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class GroupedOfferConcurrencyTest {
    private Configuration testConfiguration() {
        String mysqlUrl=System.getenv("AUTOSCALING_TEST_MYSQL_URL");
        // Hibernate creates and drops tables: never run this test against an application database.
        if(mysqlUrl!=null && !mysqlUrl.matches("jdbc:mysql://(localhost|127\\.0\\.0\\.1):[0-9]+/carehub_test(?:\\?.*)?"))
            throw new IllegalArgumentException("Use only a disposable local MySQL database named carehub_test");
        var config=new Configuration().setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
            .setProperty("hibernate.connection.driver_class",mysqlUrl==null?"org.h2.Driver":"com.mysql.cj.jdbc.Driver")
            .setProperty("hibernate.connection.url",mysqlUrl==null?"jdbc:h2:mem:"+UUID.randomUUID()+";LOCK_TIMEOUT=10000":mysqlUrl)
            .setProperty("hibernate.hbm2ddl.auto","create-drop");
        if(mysqlUrl!=null) {
            config.setProperty("hibernate.connection.username",System.getenv("AUTOSCALING_TEST_MYSQL_USER"));
            config.setProperty("hibernate.connection.password",System.getenv("AUTOSCALING_TEST_MYSQL_PASSWORD"));
        }
        for(var type:List.of(BookingRequest.class,BookingOffer.class,BookingDispatchEvent.class,BookingPaymentNotice.class,Job.class,JobProviderAssignment.class))config.addAnnotatedClass(type);
        return config;
    }
    @Test void latestOfferExpiriesReturnsEachProvidersNewestOfferTimeAsInstant() {
        try(var factory=testConfiguration().buildSessionFactory();var em=factory.createEntityManager()) {
            Instant base=Instant.parse("2026-12-07T10:00:00Z");
            em.getTransaction().begin();
            long[][] rows={{15,0},{15,300},{16,120}};
            for(long[] row:rows) {
                var o=new BookingOffer();o.setRequestId(1L);o.setProviderId(row[0]);o.setStatus("EXPIRED");
                o.setExpiresAt(base.plusSeconds(row[1]));em.persist(o);
            }
            em.getTransaction().commit();
            var repo=new JpaRepositoryFactory(em).getRepository(BookingOfferRepository.class);
            var latest=new java.util.HashMap<Long,Object>();
            repo.latestOfferExpiries(List.of(15L,16L,17L)).forEach(r -> latest.put((Long)r[0],r[1]));
            org.assertj.core.api.Assertions.assertThat(latest).containsOnlyKeys(15L,16L);
            org.assertj.core.api.Assertions.assertThat(latest.get(15L)).isEqualTo(base.plusSeconds(300));
            org.assertj.core.api.Assertions.assertThat(latest.get(16L)).isEqualTo(base.plusSeconds(120));
        }
    }
    @Test void twoConcurrentProvidersCreateExactlyOneReservationAndRevokeTheLoser() throws Exception {
        var config=testConfiguration();
        try(var factory=config.buildSessionFactory()) {
            Long requestId;var offerIds=new ArrayList<Long>();
            try(var em=factory.createEntityManager()) {
                em.getTransaction().begin();var r=new BookingRequest();r.setUserId(5L);r.setOptionId(12L);r.setMarketId(1L);
                r.setIdempotencyKey("concurrent-group");r.setStatus("MATCHING");r.setSelectionMode("OPEN_REQUEST");
                r.setExpiresAt(Instant.now().plusSeconds(600));r.setQuotedAmount(new BigDecimal("1000"));r.setCurrencyCode("LKR");
                r.setPayloadJson("{\"marketId\":1,\"booking\":{\"serviceTypeId\":3,\"optionId\":12,\"deliveryMode\":\"ONLINE\",\"paymentMethod\":\"CARD\"}}");
                em.persist(r);requestId=r.getRequestId();
                for(long pid:List.of(15L,16L)) {
                    var o=new BookingOffer();o.setRequestId(requestId);o.setProviderId(pid);o.setStatus("PENDING");
                    o.setExpiresAt(Instant.now().plusSeconds(60));em.persist(o);offerIds.add(o.getOfferId());
                }
                em.getTransaction().commit();
            }
            var count=new AtomicInteger();var pool=Executors.newFixedThreadPool(2);var gate=new CountDownLatch(1);
            try {
                var futures=new ArrayList<Future<String>>();
                for(int i=0;i<2;i++) {
                    final int index=i;
                    futures.add(pool.submit(() -> {
                        gate.await();try(var em=factory.createEntityManager()) {
                            em.getTransaction().begin();
                            try {
                                var view=service(em,count).accept(9L+index,offerIds.get(index));
                                em.getTransaction().commit();return view.status();
                            } catch(ConflictException e) {em.getTransaction().rollback();return e.getMessage();}
                        }
                    }));
                }
                gate.countDown();var outcomes=new ArrayList<String>();
                for(var f:futures)outcomes.add(f.get(90,TimeUnit.SECONDS));
                assertThat(outcomes).containsExactlyInAnyOrder("AWAITING_CUSTOMER_CONFIRMATION","Already accepted by another provider");
            } finally {pool.shutdownNow();}
            assertThat(count.get()).isEqualTo(1);
            try(var em=factory.createEntityManager()) {
                assertThat(em.createQuery("select count(j) from Job j",Long.class).getSingleResult()).isEqualTo(1);
                assertThat(em.createQuery("select o.status from BookingOffer o",String.class).getResultList()).containsExactlyInAnyOrder("ACCEPTED","CANCELLED");
                assertThat(em.createQuery("select count(e) from BookingDispatchEvent e where e.eventType='OFFER_CANCELLED'",Long.class).getSingleResult()).isEqualTo(1);
                assertThat(em.find(BookingRequest.class,requestId).getJobId()).isNotNull();
            }
        }
    }
    @Test void concurrentDuplicatePaymentCallbacksConfirmOnlyOnce() throws Exception {
        try(var factory=testConfiguration().buildSessionFactory()) {
            Long requestId;
            try(var em=factory.createEntityManager()) {
                em.getTransaction().begin();
                var j=new Job();j.setMarketId(1L);j.setAssignedServiceProviderId(15L);
                j.setExpectedAmount(new BigDecimal("1000.00"));j.setCurrencyCode("LKR");
                j.setPaymentMethod("CARD");j.setPaymentStatus("PENDING");j.setJobStatus("AWAITING_PAYMENT");
                j.setStartDatetime(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusDays(1));
                j.setExpectedEndDatetime(j.getStartDatetime().plusHours(1));em.persist(j);
                var r=new BookingRequest();r.setUserId(5L);r.setIdempotencyKey("payment-race");
                r.setJobId(j.getJobId());r.setPaymentOrderId("race-order");r.setPaymentFundingMode("PAYHERE_SANDBOX");
                r.setStatus("PAYMENT_PENDING");r.setPaymentStatus("PENDING");em.persist(r);requestId=r.getRequestId();
                em.getTransaction().commit();
            }
            var gate=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
            try {
                var results=new ArrayList<Future<?>>();
                for(int i=0;i<2;i++)results.add(pool.submit(() -> {
                    gate.await();try(var em=factory.createEntityManager()) {
                        em.getTransaction().begin();
                        try {
                            service(em,new AtomicInteger()).notification(Map.of("order_id","race-order","payment_id","payment-race",
                                    "status_code","2","payhere_amount","1000.00","payhere_currency","LKR","method","VISA"));
                            em.getTransaction().commit();
                        } catch(RuntimeException e){em.getTransaction().rollback();throw e;}
                    } return null;
                }));
                gate.countDown();for(var f:results)f.get(30,TimeUnit.SECONDS);
            } finally {pool.shutdownNow();}
            try(var em=factory.createEntityManager()) {
                assertThat(em.find(BookingRequest.class,requestId).getStatus()).isEqualTo("CONFIRMED");
                assertThat(em.createQuery("select count(n) from BookingPaymentNotice n",Long.class).getSingleResult()).isEqualTo(1);
                assertThat(em.createQuery("select count(e) from BookingDispatchEvent e where e.eventType='BOOKING_CONFIRMED'",Long.class).getSingleResult()).isEqualTo(2);
            }
        }
    }
    @Test void onlyOneWorkerCanClaimAnAutoCancelLease() throws Exception {
        try(var factory=testConfiguration().buildSessionFactory()) {
            try(var em=factory.createEntityManager()) {
                em.getTransaction().begin();var r=new BookingRequest();r.setUserId(5L);
                r.setIdempotencyKey("worker-lease");r.setJobId(99L);r.setStatus("CONFIRMED");
                em.persist(r);em.getTransaction().commit();
            }
            var pool=Executors.newFixedThreadPool(2);var gate=new CountDownLatch(1);
            try {
                var results=new ArrayList<Future<Integer>>();
                for(int i=0;i<2;i++)results.add(pool.submit(() -> {
                    gate.await();try(var em=factory.createEntityManager()) {
                        em.getTransaction().begin();var repo=new JpaRepositoryFactory(em).getRepository(BookingRequestRepository.class);
                        var now=Instant.now();int claimed=repo.claimAutoCancel(99L,now,now.plusSeconds(900));
                        em.getTransaction().commit();return claimed;
                    }
                }));
                gate.countDown();assertThat(List.of(results.get(0).get(30,TimeUnit.SECONDS),results.get(1).get(30,TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder(0,1);
            } finally {pool.shutdownNow();}
        }
    }
    private BookingRequestService service(EntityManager em,AtomicInteger count) {
        var repos=new JpaRepositoryFactory(em);
        var providers=mock(com.jobhub.repository.provider.ServiceProviderRepository.class);
        for(long pid:List.of(15L,16L)) {
            var p=new ServiceProvider();p.setServiceProviderId(pid);p.setUserId(pid-6);
            when(providers.findById(pid)).thenReturn(Optional.of(p));when(providers.findByUserId(pid-6)).thenReturn(Optional.of(p));
        }
        var policies=mock(BookingRequestPolicyRepository.class);var p=new BookingRequestPolicy();p.setEnabled(true);
        when(policies.findById(12L)).thenReturn(Optional.of(p));
        var bookings=mock(CustomerBookingService.class);
        when(bookings.reserveRequestBooking(eq(5L),any())).thenAnswer(inv -> {
            com.jobhub.dto.job.CreateBookingRequest selected=inv.getArgument(1);
            count.incrementAndGet();var j=new Job();j.setMarketId(1L);j.setExpectedAmount(new BigDecimal("1000"));j.setCurrencyCode("LKR");j.setAssignedServiceProviderId(selected.providerId());
            em.persist(j);return j;
        });
        var markets=mock(com.jobhub.repository.market.MarketRepository.class);var market=new com.jobhub.entity.market.Market();market.setTimezone("UTC");
        when(markets.findById(1L)).thenReturn(Optional.of(market));
        return new BookingRequestService(repos.getRepository(BookingRequestRepository.class),repos.getRepository(BookingOfferRepository.class),policies,
            repos.getRepository(BookingDispatchEventRepository.class),repos.getRepository(BookingPaymentNoticeRepository.class),mock(com.jobhub.repository.provider.ServiceOptionRepository.class),
            providers,markets,mock(com.jobhub.repository.auth.UserRepository.class),repos.getRepository(JobRepository.class),
            mock(CustomerDiscoveryService.class),bookings,mock(com.jobhub.payments.PayHereBookingCheckout.class),mock(BookingCodeCipher.class),
            new ObjectMapper().findAndRegisterModules(),mock(com.jobhub.service.audit.AuditService.class),mock(com.jobhub.service.finance.WalletService.class),
            mock(com.jobhub.payments.PaymentGateway.class),mock(com.jobhub.repository.finance.PaymentInstrumentRepository.class),
            mock(LiveTrackingService.class),mock(com.jobhub.repository.provider.ServiceCustomFieldRepository.class),mock(com.jobhub.service.customer.ProviderRotation.class));
    }
}

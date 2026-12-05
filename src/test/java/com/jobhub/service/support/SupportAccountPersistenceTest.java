package com.jobhub.service.support;

import com.jobhub.entity.account.AccountDeletionRequest;
import com.jobhub.entity.auth.*;
import com.jobhub.entity.customer.Customer;
import com.jobhub.entity.finance.GatewayIntent;
import com.jobhub.entity.finance.PaymentInstrument;
import com.jobhub.entity.finance.Wallet;
import com.jobhub.entity.job.*;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.entity.support.*;
import com.jobhub.repository.account.AccountDeletionQueries;
import com.jobhub.repository.account.AccountDeletionRequestRepository;
import com.jobhub.repository.auth.LoginHistoryRepository;
import com.jobhub.repository.support.*;
import jakarta.persistence.EntityManager;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs every new JPQL query (repositories are built, so @Query text is validated) on H2. */
class SupportAccountPersistenceTest {
    org.hibernate.SessionFactory factory;
    EntityManager em;
    JpaRepositoryFactory repos;

    @BeforeEach
    void setUp() {
        Configuration c = new Configuration();
        for (Class<?> type : List.of(User.class, UserDevice.class, VerificationToken.class, LoginHistory.class,
                Customer.class, ServiceProvider.class, Job.class, JobProviderAssignment.class, BookingRequest.class,
                Wallet.class, GatewayIntent.class, NoShowClaim.class, ProviderPenalty.class, PaymentInstrument.class,
                AccountDeletionRequest.class, HelpFaq.class, SupportContact.class, SupportTicket.class,
                SupportTicketMessage.class, LegalDocument.class)) {
            c.addAnnotatedClass(type);
        }
        factory = c.setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID() + ";NON_KEYWORDS=USER,VALUE")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
        em = factory.createEntityManager();
        em.getTransaction().begin();
        repos = new JpaRepositoryFactory(em);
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

    @Test
    void deletionBlockerCounts() {
        var queries = new AccountDeletionQueries(em);
        Customer customer = new Customer(); customer.setUserId(1L); persist(customer);
        ServiceProvider provider = new ServiceProvider(); provider.setUserId(2L); persist(provider);
        Job active = new Job(); active.setCustomerId(customer.getCustomerId()); active.setJobStatus("CONFIRMED"); persist(active);
        Job done = new Job(); done.setCustomerId(customer.getCustomerId()); done.setJobStatus("COMPLETED"); persist(done);
        JobProviderAssignment team = new JobProviderAssignment(); team.setJobId(active.getJobId());
        team.setServiceProviderId(provider.getServiceProviderId()); team.setStatus("ACCEPTED"); persist(team);
        BookingRequest open = new BookingRequest(); open.setUserId(1L); open.setStatus("MATCHING"); persist(open);
        Wallet real = new Wallet(); real.setUserId(2L); real.setCurrencyCode("LKR"); real.setAvailableBalance(new BigDecimal("10")); persist(real);
        Wallet mock = new Wallet(); mock.setUserId(1L); mock.setCurrencyCode("LKR"); mock.setFundingMode("MOCK"); mock.setAvailableBalance(new BigDecimal("10")); persist(mock);

        assertThat(queries.activeCustomerBookings(1L)).isEqualTo(1);
        assertThat(queries.activeProviderBookings(2L)).isEqualTo(1);
        team.setStatus("REMOVED"); em.flush();
        assertThat(queries.activeProviderBookings(2L)).isZero();
        assertThat(queries.openBookingRequests(1L)).isEqualTo(1);
        assertThat(queries.fundedWallets(2L)).isEqualTo(1);
        assertThat(queries.fundedWallets(1L)).isZero();
        assertThat(queries.pendingPayments(1L)).isZero();
        assertThat(queries.openNoShowClaims(1L)).isZero();
        assertThat(queries.outstandingPenalties(2L)).isZero();
        assertThat(queries.paymentInstruments(1L)).isEmpty();

        UserDevice device = new UserDevice(); device.setUserId(1L); persist(device);
        VerificationToken token = new VerificationToken(); token.setUserId(1L); token.setType("PHONE_CHANGE"); persist(token);
        queries.deleteDevices(1L);
        queries.deleteVerificationTokens(1L);
        em.clear();
        assertThat(em.find(UserDevice.class, device.getDeviceId())).isNull();
        assertThat(em.find(VerificationToken.class, token.getVerificationId())).isNull();
    }

    @Test
    void deletionQueueAndLoginHistory() {
        var requests = repos.getRepository(AccountDeletionRequestRepository.class);
        LocalDateTime now = LocalDateTime.now();
        AccountDeletionRequest blocked = request(5L, now.minusDays(3));
        blocked.setLastBlockedAt(now.minusMinutes(5)); em.flush();
        AccountDeletionRequest fresh = request(6L, now.minusDays(1));
        request(7L, now.plusDays(2));
        var due = requests.findDueRequests(now, PageRequest.of(0, 10));
        assertThat(due).extracting(AccountDeletionRequestRepository.DueRequest::getRequestId)
                .containsExactly(fresh.getRequestId(), blocked.getRequestId());
        assertThat(due).extracting(AccountDeletionRequestRepository.DueRequest::getUserId)
                .containsExactly(6L, 5L);
        assertThat(requests.existsByUserIdAndStatus(5L, "PENDING")).isTrue();
        assertThat(requests.lockById(fresh.getRequestId())).isPresent();

        var history = repos.getRepository(LoginHistoryRepository.class);
        LoginHistory failure = new LoginHistory(); failure.setUserId(5L); failure.setProvider("REAUTH"); failure.setStatus("FAILED");
        persist(failure);
        assertThat(history.countByUserIdAndProviderAndStatusAndCreatedAtAfter(5L, "REAUTH", "FAILED", now.minusMinutes(15))).isEqualTo(1);
    }

    private AccountDeletionRequest request(Long userId, LocalDateTime scheduledFor) {
        AccountDeletionRequest r = new AccountDeletionRequest();
        r.setUserId(userId); r.setStatus("PENDING"); r.setRequestedAt(scheduledFor.minusDays(7)); r.setScheduledFor(scheduledFor);
        return persist(r);
    }

    @Test
    void helpContentQueries() {
        var faqs = repos.getRepository(HelpFaqRepository.class);
        var contacts = repos.getRepository(SupportContactRepository.class);
        faq(null, "en", "ALL", 2); faq(1L, "en", "SERVICE_PROVIDER", 1); faq(2L, "en", "ALL", 0);
        faq(null, "en", "CUSTOMER", 0); faq(null, "si", "ALL", 0);
        assertThat(faqs.findVisible("en", List.of("SERVICE_PROVIDER", "ALL"), 1L)).extracting(HelpFaq::getSortOrder).containsExactly(1, 2);
        assertThat(faqs.findVisible("en", List.of("SERVICE_PROVIDER", "ALL"), null)).hasSize(1);
        assertThat(faqs.search(null, null, null, null, PageRequest.of(0, 10)).getTotalElements()).isEqualTo(5);
        assertThat(faqs.search(1L, "en", "SERVICE_PROVIDER", "ACTIVE", PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);

        SupportContact phone = new SupportContact(); phone.setAudience("ALL"); phone.setChannel("PHONE"); phone.setLabel("Call us");
        phone.setValue("+94110000000"); phone.setStatus("ACTIVE"); phone.setMarketId(1L); persist(phone);
        SupportContact tamil = new SupportContact(); tamil.setAudience("ALL"); tamil.setChannel("EMAIL"); tamil.setLabel("Email");
        tamil.setValue("ta@example.com"); tamil.setStatus("ACTIVE"); tamil.setLanguage("ta"); persist(tamil);
        assertThat(contacts.findVisible("en", List.of("SERVICE_PROVIDER", "ALL"), 1L)).containsExactly(phone);
        assertThat(contacts.search(null, null)).hasSize(2);
    }

    private void faq(Long marketId, String language, String audience, int sortOrder) {
        HelpFaq f = new HelpFaq(); f.setMarketId(marketId); f.setLanguage(language); f.setAudience(audience);
        f.setQuestion("Q" + sortOrder); f.setAnswer("A"); f.setSortOrder(sortOrder); f.setStatus("ACTIVE");
        persist(f);
    }

    @Test
    void ticketAndLegalQueries() {
        var tickets = repos.getRepository(SupportTicketRepository.class);
        var messages = repos.getRepository(SupportTicketMessageRepository.class);
        SupportTicket a = ticket(10L, "OPEN"), b = ticket(10L, "CLOSED"), other = ticket(11L, "OPEN");
        b.setUnreadReplies(2); em.flush();
        assertThat(tickets.findPage(10L, List.of("OPEN", "CLOSED"), Long.MAX_VALUE, PageRequest.of(0, 1)))
                .containsExactly(b);
        assertThat(tickets.findPage(10L, List.of("OPEN", "CLOSED"), b.getTicketId(), PageRequest.of(0, 5))).containsExactly(a);
        assertThat(tickets.findByTicketIdAndUserId(other.getTicketId(), 10L)).isEmpty();
        assertThat(tickets.adminSearch(List.of("OPEN"), null, null, null, PageRequest.of(0, 10)).getTotalElements()).isEqualTo(2);
        assertThat(tickets.adminSearch(List.of("OPEN"), "SERVICE_PROVIDER", 1L, 11L, PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);
        assertThat(tickets.countByUserIdAndCreatedAtAfter(10L, LocalDateTime.now().minusHours(1))).isEqualTo(2);
        assertThat(tickets.markRead(b.getTicketId())).isEqualTo(1);
        assertThat(tickets.findById(b.getTicketId()).orElseThrow().getUnreadReplies()).isZero();
        assertThat(tickets.lockById(a.getTicketId())).isPresent();
        SupportTicketMessage m = new SupportTicketMessage(); m.setTicketId(a.getTicketId()); m.setAuthorType("USER");
        m.setAuthorUserId(10L); m.setBody("Hello"); persist(m);
        assertThat(messages.findAllByTicketIdOrderByMessageIdAsc(a.getTicketId())).hasSize(1);

        var legal = repos.getRepository(LegalDocumentRepository.class);
        LegalDocument d = new LegalDocument(); d.setType("PRIVACY_POLICY"); d.setAudience("ALL"); d.setLanguage("en");
        d.setVersion("1.0"); d.setTitle("Privacy"); d.setUrl("https://example.com/p"); d.setEffectiveDate(LocalDate.now().minusDays(1));
        d.setStatus("PUBLISHED"); persist(d);
        assertThat(legal.findEffective(LocalDate.now(), List.of("SERVICE_PROVIDER", "ALL"), List.of("si", "en"), 1L)).containsExactly(d);
        assertThat(legal.findEffective(LocalDate.now().minusDays(2), List.of("ALL"), List.of("en"), null)).isEmpty();
        assertThat(legal.existsByTypeAndAudienceAndLanguageAndVersionAndStatusIn("PRIVACY_POLICY", "ALL", "en", "1.0", List.of("PUBLISHED"))).isTrue();
        assertThat(legal.search(null, null, null, PageRequest.of(0, 10)).getTotalElements()).isEqualTo(1);
    }

    private SupportTicket ticket(Long userId, String status) {
        SupportTicket t = new SupportTicket(); t.setUserId(userId); t.setAudience("SERVICE_PROVIDER"); t.setMarketId(1L);
        t.setCategory("OTHER"); t.setSubject("Help"); t.setStatus(status); t.setLastMessageAt(LocalDateTime.now());
        t.setLastMessageBy("USER");
        return persist(t);
    }
}

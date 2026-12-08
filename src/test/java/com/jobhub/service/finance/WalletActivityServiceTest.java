package com.jobhub.service.finance;

import com.jobhub.dto.customer.WalletActivityApi.Item;
import com.jobhub.dto.customer.WalletApi.Balance;
import com.jobhub.entity.finance.*;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.provider.ServiceOption;
import com.jobhub.entity.provider.ServiceProviderType;
import com.jobhub.exception.InvalidInputException;
import com.jobhub.repository.finance.PaymentInstrumentRepository;
import com.jobhub.repository.finance.WalletActivityQueries;
import com.jobhub.repository.finance.WalletRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.repository.provider.ServiceOptionRepository;
import com.jobhub.repository.provider.ServiceProviderTypeRepository;
import jakarta.persistence.EntityManager;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Runs the real JPQL on H2 with fixed timestamps, including same-time ties across both sources. */
class WalletActivityServiceTest {
    static final long PROVIDER = 9L, CUSTOMER = 5L;
    static final LocalDateTime T10 = LocalDateTime.of(2026, 12, 1, 10, 0), T11 = T10.plusHours(1),
            T1130 = T11.plusMinutes(30), T12 = T10.plusHours(2);

    org.hibernate.SessionFactory factory;
    EntityManager em;
    WalletActivityService service;
    Wallet wallet;
    GatewayIntent topupDone, withdrawPending, withdrawFailed, topupPending;
    WalletOperation earning, penalty;
    BankAccountService bankAccounts = mock(BankAccountService.class);
    PaymentInstrumentRepository instruments = mock(PaymentInstrumentRepository.class);

    @BeforeEach
    void setUp() {
        factory = new Configuration().addAnnotatedClass(Wallet.class).addAnnotatedClass(WalletOperation.class)
                .addAnnotatedClass(WalletLedgerEntry.class).addAnnotatedClass(GatewayIntent.class)
                .setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory();
        em = factory.createEntityManager();
        em.getTransaction().begin();
        wallet = wallet(PROVIDER);
        Wallet customerWallet = wallet(CUSTOMER);

        topupDone = intent(PROVIDER, "TOPUP", "SUCCEEDED", "100", null, T10);
        ledger(op("GATEWAY:" + topupDone.getIntentId() + ":TOPUP", "TOPUP", PROVIDER, null, "100", "POSTED", T10),
                wallet, "AVAILABLE", "100");
        withdrawPending = intent(PROVIDER, "WITHDRAWAL", "PENDING", "40", 77L, T11);
        var reserve = op("GATEWAY:" + withdrawPending.getIntentId() + ":WITHDRAW_RESERVE", "WITHDRAW_RESERVE", PROVIDER, null, "40", "POSTED", T11);
        ledger(reserve, wallet, "AVAILABLE", "-40"); ledger(reserve, wallet, "RESERVED", "40");
        withdrawFailed = intent(PROVIDER, "WITHDRAWAL", "FAILED", "25", 77L, T1130);
        var reserve2 = op("GATEWAY:" + withdrawFailed.getIntentId() + ":WITHDRAW_RESERVE", "WITHDRAW_RESERVE", PROVIDER, null, "25", "POSTED", T1130);
        ledger(reserve2, wallet, "AVAILABLE", "-25"); ledger(reserve2, wallet, "RESERVED", "25");
        var release = op("GATEWAY:" + withdrawFailed.getIntentId() + ":WITHDRAW_RELEASE", "WITHDRAW_RELEASE", PROVIDER, null, "25", "POSTED", T1130);
        ledger(release, wallet, "RESERVED", "-25"); ledger(release, wallet, "AVAILABLE", "25");
        topupPending = intent(PROVIDER, "TOPUP", "PENDING", "500", null, T12);

        earning = op("CARD:70:SETTLE", "CARD_BOOKING_SETTLE", CUSTOMER, 70L, "5000", "POSTED", T12);
        earning.setPlatformFee(new BigDecimal("500.0000")); earning.setProviderEarnings(new BigDecimal("4500.0000"));
        ledger(earning, null, "PAYHERE_CLEARING", "-5000"); ledger(earning, wallet, "AVAILABLE", "4500");
        ledger(earning, null, "PLATFORM_FEE", "500");
        penalty = op("PENALTY:3", "PROVIDER_PENALTY", PROVIDER, 71L, "300", "POSTED", T12);
        ledger(penalty, wallet, "AVAILABLE", "-300"); ledger(penalty, customerWallet, "AVAILABLE", "300");
        // Never listed: unposted approval (no ledger), another user's intent, a card-booking intent.
        op("BOOKING:72:SETTLE", "BOOKING_SETTLE", CUSTOMER, 72L, "1000", "PENDING_APPROVAL", T12);
        intent(CUSTOMER, "TOPUP", "PENDING", "9", null, T12);
        intent(PROVIDER, "CARD", "PENDING", "9", null, T12);
        em.flush();
        em.clear();

        WalletService walletService = mock(WalletService.class);
        when(walletService.get(PROVIDER, "LKR")).thenReturn(new Balance(wallet.getWalletId(), "LKR",
                new BigDecimal("4235.00"), new BigDecimal("40.00"), BigDecimal.ZERO, "ACTIVE", "MOCK"));
        JobRepository jobs = mock(JobRepository.class);
        Job job = new Job(); job.setJobId(70L); job.setServiceProviderTypeId(3L); job.setServiceOptionId(13L);
        Job penalised = new Job(); penalised.setJobId(71L); penalised.setServiceProviderTypeId(3L); penalised.setServiceOptionId(13L);
        when(jobs.findAllById(any())).thenReturn(List.of(job, penalised));
        ServiceOptionRepository options = mock(ServiceOptionRepository.class);
        ServiceOption option = new ServiceOption(); option.setOptionId(13L); option.setName("Hospital Care");
        when(options.findAllById(any())).thenReturn(List.of(option));
        ServiceProviderTypeRepository types = mock(ServiceProviderTypeRepository.class);
        ServiceProviderType type = new ServiceProviderType(); type.setServiceProviderTypeId(3L); type.setName("Caregiver");
        when(types.findAllById(any())).thenReturn(List.of(type));
        PaymentInstrument bank = new PaymentInstrument(); bank.setMethodId(77L); bank.setProvider("BANK_TRANSFER");
        bank.setType("BANK_ACCOUNT"); bank.setDisplayLabel("Commercial Bank of Ceylon •••• 4567"); bank.setStatus("VERIFIED");
        when(instruments.findAllByMethodIdIn(any())).thenReturn(List.of(bank));
        var summary = new com.jobhub.dto.customer.BankAccountApi.Summary(3L, "7056", "Commercial Bank of Ceylon", 40L, "012",
                "Kollupitiya", "Madu Perera", "•••• 4567", "LKR", 1L, "VERIFIED", null, null, null, true);
        when(bankAccounts.methods(List.of(bank))).thenReturn(List.of(new com.jobhub.dto.customer.GatewayApi.Method(
                77L, "BANK_ACCOUNT", bank.getDisplayLabel(), null, "VERIFIED", true, summary)));

        WalletRepository wallets = new JpaRepositoryFactory(em).getRepository(WalletRepository.class);
        service = new WalletActivityService(wallets, walletService, new WalletActivityQueries(em), instruments,
                bankAccounts, jobs, options, types);
    }

    @AfterEach
    void tearDown() {
        em.getTransaction().rollback();
        em.close();
        factory.close();
    }

    @Test
    void pagesBothSourcesInOneStableOrderWithoutDuplicateLedgerRows() {
        List<String> ids = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            var page = service.list(PROVIDER, "LKR", null, null, 2, cursor);
            assertThat(page.items()).hasSizeLessThanOrEqualTo(2);
            page.items().forEach(i -> ids.add(i.activityId()));
            cursor = page.nextCursor();
            pages++;
        } while (cursor != null);

        assertThat(pages).isEqualTo(3);
        assertThat(ids).containsExactly("intent:" + topupPending.getIntentId(), "operation:" + penalty.getOperationId(),
                "operation:" + earning.getOperationId(), "intent:" + withdrawFailed.getIntentId(),
                "intent:" + withdrawPending.getIntentId(), "intent:" + topupDone.getIntentId());
    }

    @Test
    void itemsCarryStatusMoneyBucketsMethodBookingAndEarnings() {
        var page = service.list(PROVIDER, "LKR", List.of("ALL"), List.of("ALL"), 20, null);
        assertThat(page.pendingCount()).isEqualTo(2);
        assertThat(page.wallet().available()).isEqualByComparingTo("4235");
        assertThat(page.nextCursor()).isNull();

        Item pending = find(page.items(), "intent:" + withdrawPending.getIntentId());
        assertThat(pending.type()).isEqualTo("WITHDRAWAL");
        assertThat(pending.status()).isEqualTo("PENDING");
        assertThat(pending.direction()).isEqualTo("DEBIT");
        assertThat(pending.amount()).isEqualTo(new BigDecimal("40.00"));
        assertThat(pending.walletChanges()).extracting(c -> c.bucket() + " " + c.delta())
                .containsExactly("AVAILABLE -40.00", "RESERVED 40.00");
        assertThat(pending.actions()).containsExactly("CHECK_STATUS");
        assertThat(pending.statusPath()).isEqualTo("/api/v1/me/payment-intents/" + withdrawPending.getIntentId());
        assertThat(pending.paymentMethod().maskedAccountNumber()).isEqualTo("•••• 4567");
        assertThat(pending.paymentMethod().bankName()).isEqualTo("Commercial Bank of Ceylon");
        assertThat(pending.ledgerOperationIds()).hasSize(1);
        assertThat(pending.createdAt()).isNotNull();

        Item failed = find(page.items(), "intent:" + withdrawFailed.getIntentId());
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.walletChanges()).isEmpty();
        assertThat(failed.ledgerOperationIds()).hasSize(2);
        assertThat(failed.actions()).isEmpty();

        Item earned = find(page.items(), "operation:" + earning.getOperationId());
        assertThat(earned.type()).isEqualTo("EARNING");
        assertThat(earned.status()).isEqualTo("COMPLETED");
        assertThat(earned.direction()).isEqualTo("CREDIT");
        assertThat(earned.amount()).isEqualTo(new BigDecimal("4500.00"));
        assertThat(earned.booking().serviceName()).isEqualTo("Caregiver");
        assertThat(earned.booking().optionName()).isEqualTo("Hospital Care");
        assertThat(earned.earnings().grossAmount()).isEqualTo(new BigDecimal("5000.00"));
        assertThat(earned.earnings().platformFee()).isEqualTo(new BigDecimal("500.00"));
        assertThat(earned.earnings().netEarnings()).isEqualTo(new BigDecimal("4500.00"));
        assertThat(earned.walletChanges()).extracting(c -> c.bucket()).containsExactly("AVAILABLE");
        assertThat(earned.actions()).containsExactly("VIEW_BOOKING");

        Item fined = find(page.items(), "operation:" + penalty.getOperationId());
        assertThat(fined.type()).isEqualTo("PENALTY");
        assertThat(fined.direction()).isEqualTo("DEBIT");
        assertThat(fined.amount()).isEqualTo(new BigDecimal("300.00"));
        assertThat(fined.earnings()).isNull();
    }

    @Test
    void filtersRunBeforePaging() {
        assertThat(ids(service.list(PROVIDER, "LKR", null, List.of("EARNING"), 1, null).items()))
                .containsExactly("operation:" + earning.getOperationId());
        assertThat(ids(service.list(PROVIDER, "LKR", List.of("pending"), null, 20, null).items()))
                .containsExactly("intent:" + topupPending.getIntentId(), "intent:" + withdrawPending.getIntentId());
        assertThat(ids(service.list(PROVIDER, "LKR", List.of("FAILED"), List.of("WITHDRAWAL"), 20, null).items()))
                .containsExactly("intent:" + withdrawFailed.getIntentId());
        assertThat(ids(service.list(PROVIDER, "LKR", List.of("COMPLETED"), List.of("TOPUP,EARNING"), 20, null).items()))
                .containsExactly("operation:" + earning.getOperationId(), "intent:" + topupDone.getIntentId());
        assertThat(service.list(PROVIDER, "LKR", List.of("REFUNDED"), null, 20, null).items()).isEmpty();
        assertThat(ids(service.list(PROVIDER, "LKR", null, List.of("PENALTY"), 20, null).items()))
                .containsExactly("operation:" + penalty.getOperationId());
        assertThat(ids(service.list(CUSTOMER, "LKR", null, List.of("COMPENSATION"), 20, null).items()))
                .containsExactly("operation:" + penalty.getOperationId());
    }

    @Test
    void rejectsBadFiltersAndMismatchedCursors() {
        String cursor = service.list(PROVIDER, "LKR", null, null, 1, null).nextCursor();
        assertThat(cursor).startsWith("w1.");
        assertThatThrownBy(() -> service.list(PROVIDER, "LKR", null, List.of("EARNING"), 1, cursor))
                .isInstanceOf(InvalidInputException.class).extracting("code").isEqualTo("CURSOR_FILTER_MISMATCH");
        assertThatThrownBy(() -> service.list(PROVIDER, "LKR", List.of("DONE"), null, 1, null))
                .isInstanceOf(InvalidInputException.class).extracting("code").isEqualTo("INVALID_ACTIVITY_FILTER");
        assertThatThrownBy(() -> service.list(PROVIDER, "LKR", null, List.of("PAYOUT"), 1, null))
                .isInstanceOf(InvalidInputException.class).extracting("code").isEqualTo("INVALID_ACTIVITY_FILTER");
        assertThatThrownBy(() -> service.list(PROVIDER, "LKR", null, null, 101, null)).hasMessage("limit must be between 1 and 100");
        assertThatThrownBy(() -> service.list(PROVIDER, "LKR", null, null, 1, "502")).hasMessage("Invalid cursor");
        assertThatThrownBy(() -> service.list(PROVIDER, "USD", null, null, 1, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void userWithoutWalletGetsAnEmptyList() {
        var page = service.list(404L, "LKR", null, null, 20, null);
        assertThat(page.items()).isEmpty();
        assertThat(page.wallet()).isNull();
        assertThat(page.nextCursor()).isNull();
    }

    // ---------- fixtures ----------

    private static List<String> ids(List<Item> items) {
        return items.stream().map(Item::activityId).toList();
    }

    private static Item find(List<Item> items, String id) {
        return items.stream().filter(i -> i.activityId().equals(id)).findFirst().orElseThrow();
    }

    private Wallet wallet(Long userId) {
        Wallet w = new Wallet(); w.setUserId(userId); w.setCurrencyCode("LKR"); w.setStatus("ACTIVE");
        w.setAvailableBalance(BigDecimal.ZERO); w.setReservedBalance(BigDecimal.ZERO); w.setPendingBalance(BigDecimal.ZERO);
        em.persist(w);
        return w;
    }

    private GatewayIntent intent(Long userId, String purpose, String status, String amount, Long methodId, LocalDateTime at) {
        GatewayIntent i = new GatewayIntent(); i.setUserId(userId); i.setProvider("MOCK"); i.setPurpose(purpose);
        i.setStatus(status); i.setCurrencyCode("LKR"); i.setAmount(new BigDecimal(amount)); i.setMethodId(methodId);
        i.setRequestKey(UUID.randomUUID().toString().replace("-", "")); i.setRequestHash("h");
        em.persist(i);
        em.flush();
        em.createQuery("update GatewayIntent i set i.createdAt = :t, i.updatedAt = :t where i.intentId = :id")
                .setParameter("t", at).setParameter("id", i.getIntentId()).executeUpdate();
        return i;
    }

    private WalletOperation op(String key, String type, Long owner, Long jobId, String amount, String status, LocalDateTime at) {
        WalletOperation o = new WalletOperation(); o.setOperationKey(key); o.setType(type); o.setOwnerUserId(owner);
        o.setJobId(jobId); o.setCurrencyCode("LKR"); o.setAmount(new BigDecimal(amount)); o.setStatus(status);
        em.persist(o);
        em.flush();
        em.createQuery("update WalletOperation o set o.createdAt = :t where o.operationId = :id")
                .setParameter("t", at).setParameter("id", o.getOperationId()).executeUpdate();
        return o;
    }

    private void ledger(WalletOperation op, Wallet target, String bucket, String delta) {
        WalletLedgerEntry e = new WalletLedgerEntry(); e.setOperationId(op.getOperationId());
        e.setWalletId(target == null ? null : target.getWalletId());
        e.setAccountKey(target == null ? "SYSTEM:" + bucket : "WALLET:" + target.getWalletId());
        e.setBucket(bucket); e.setCurrencyCode("LKR"); e.setDelta(new BigDecimal(delta));
        em.persist(e);
    }
}

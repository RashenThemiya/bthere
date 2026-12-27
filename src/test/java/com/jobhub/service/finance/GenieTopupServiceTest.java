package com.jobhub.service.finance;

import com.jobhub.dto.customer.WalletApi.Balance;
import com.jobhub.dto.customer.WalletApi.Topup;
import com.jobhub.dto.job.BookingRequestsApi.Checkout;
import com.jobhub.entity.auth.User;
import com.jobhub.entity.finance.GatewayIntent;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.payments.GenieBookingCheckout;
import com.jobhub.payments.GenieBookingCheckout.SavedCardCharge;
import com.jobhub.payments.GenieBookingCheckout.Transaction;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.finance.GatewayIntentRepository;
import com.jobhub.service.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GenieTopupServiceTest {
    @Mock GenieBookingCheckout genie;
    @Mock GenieCardService cards;
    @Mock GatewayIntentRepository intents;
    @Mock UserRepository users;
    @Mock WalletService wallets;
    @Mock AuditService audit;
    GenieTopupService service;
    final Map<Long, GatewayIntent> saved = new HashMap<>();

    @BeforeEach void setup() {
        service = new GenieTopupService(genie, cards, intents, users, wallets, audit, new BigDecimal("100"), new BigDecimal("100000"));
        lenient().when(genie.fundingMode()).thenReturn("GENIE");
        lenient().when(genie.returnUrl()).thenReturn("https://api.example/api/v1/payments/genie/return");
        lenient().when(users.lockById(anyLong())).thenAnswer(i -> {
            var u = new User(); u.setUserId(i.getArgument(0)); u.setStatus("ACTIVE"); return Optional.of(u);
        });
        lenient().when(intents.save(any())).thenAnswer(i -> {
            GatewayIntent x = i.getArgument(0);
            if (x.getIntentId() == null) x.setIntentId((long) saved.size() + 70);
            saved.put(x.getIntentId(), x); return x;
        });
        lenient().when(intents.findById(anyLong())).thenAnswer(i -> Optional.ofNullable(saved.get(i.getArgument(0))));
        lenient().when(intents.lockOwned(anyLong(), anyLong())).thenAnswer(i -> Optional.ofNullable(saved.get(i.getArgument(0)))
                .filter(x -> x.getUserId().equals(i.getArgument(1))));
        lenient().when(intents.findByUserIdAndProviderAndRequestKey(anyLong(), eq("GENIE"), anyString()))
                .thenAnswer(i -> saved.values().stream().filter(x -> x.getUserId().equals(i.getArgument(0))
                        && x.getRequestKey().equals(i.getArgument(2))).findFirst());
        lenient().when(intents.findFirstByProviderAndExternalId(eq("GENIE"), anyString()))
                .thenAnswer(i -> saved.values().stream().filter(x -> i.getArgument(1).equals(x.getExternalId())).findFirst());
        lenient().when(wallets.list(anyLong())).thenReturn(List.of());
    }

    Transaction tx(String id, String state, long cents, Long intentId) {
        return new Transaction(id, state, cents, "LKR", "TOPUP-" + intentId + "-abc123def456", "https://pay.genie/" + id, "CARD", "VISA");
    }

    @Test void newCardTopupReturnsTheGeniePageAndCreditsOnceWhenGenieConfirms() {
        when(genie.topupCheckout(startsWith("TOPUP-70-"), eq("TOPUP-70"), eq(new BigDecimal("2500.00")), isNull(), eq(false), eq(70L), any()))
                .thenReturn(tx("tx1", "INITIATED", 250000, 70L));
        var started = service.start(25L, "LKR", new Topup(new BigDecimal("2500.00"), null, null, null), "k1", "1.2.3.4");
        assertThat(started.status()).isEqualTo("PENDING");
        assertThat(started.provider()).isEqualTo("GENIE");
        assertThat(started.checkout().launchMode()).isEqualTo(Checkout.REDIRECT);
        assertThat(started.checkout().actionUrl()).isEqualTo("https://pay.genie/tx1");
        assertThat(started.checkout().returnUrl()).endsWith("/genie/return");
        // Same key, same body: the same intent and page, no second Genie transaction.
        assertThat(service.start(25L, "LKR", new Topup(new BigDecimal("2500.00"), null, null, null), "k1", null).intentId()).isEqualTo(70L);
        verify(genie, times(1)).topupCheckout(any(), any(), any(), any(), anyBoolean(), any(), any());
        assertThatThrownBy(() -> service.start(25L, "LKR", new Topup(new BigDecimal("3000.00"), null, null, null), "k1", null))
                .isInstanceOf(ConflictException.class);

        when(genie.fetch("tx1")).thenReturn(tx("tx1", "CONFIRMED", 250000, 70L));
        assertThat(service.handles("tx1")).isTrue();
        service.genieNotification("tx1");
        var refreshed = service.refresh(25L, 70L);
        assertThat(refreshed.status()).isEqualTo("SUCCEEDED");
        assertThat(refreshed.checkout()).isNull();
        verify(wallets, times(1)).cardTopup(25L, "LKR", new BigDecimal("2500.00"), 70L, "GENIE", "tx1");
    }

    @Test void amountMismatchOrOtherOrderIsIgnored() {
        when(genie.topupCheckout(any(), any(), any(), any(), anyBoolean(), any(), any())).thenReturn(tx("tx2", "INITIATED", 50000, 70L));
        service.start(25L, "LKR", new Topup(new BigDecimal("500"), null, null, null), "k2", null);
        when(genie.fetch("tx2")).thenReturn(tx("tx2", "CONFIRMED", 10000, 70L));
        assertThat(service.refresh(25L, 70L).status()).isEqualTo("PENDING");
        when(genie.fetch("tx2")).thenReturn(new Transaction("tx2", "CONFIRMED", 50000L, "LKR", "BOOKING-1", null, null, null));
        assertThat(service.refresh(25L, 70L).status()).isEqualTo("PENDING");
        verify(wallets, never()).cardTopup(any(), any(), any(), any(), any(), any());
    }

    @Test void savedCardChargedDirectlyIsCreditedAtOnce() {
        when(cards.ownerOf(25L, "card9")).thenReturn("cust-1");
        when(genie.chargeSavedTopup(startsWith("TOPUP-70-"), eq("TOPUP-70"), any(), eq("cust-1"), eq("card9"), eq("1.2.3.4"), eq(70L), any()))
                .thenReturn(new SavedCardCharge("tx3", tx("tx3", "CONFIRMED", 100000, 70L)));
        var r = service.start(25L, "LKR", new Topup(new BigDecimal("1000"), null, "card9", null), "k3", "1.2.3.4");
        assertThat(r.status()).isEqualTo("SUCCEEDED");
        assertThat(r.checkout().launchMode()).isEqualTo(Checkout.NONE);
        verify(wallets).cardTopup(25L, "LKR", new BigDecimal("1000.00"), 70L, "GENIE", "tx3");
    }

    @Test void savedCardNeedingOtpReturnsTheGeniePage() {
        when(cards.ownerOf(25L, "card9")).thenReturn("cust-1");
        when(genie.chargeSavedTopup(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new SavedCardCharge("tx4", tx("tx4", "INITIATED", 100000, 70L)));
        var r = service.start(25L, "LKR", new Topup(new BigDecimal("1000"), null, "card9", null), "k4", null);
        assertThat(r.status()).isEqualTo("PENDING");
        assertThat(r.checkout().launchMode()).isEqualTo(Checkout.REDIRECT);
        assertThat(r.checkout().actionUrl()).isEqualTo("https://pay.genie/tx4");
    }

    @Test void limitsTestMoneyWalletsAndFrozenWalletsAreRefusedBeforeCharging() {
        assertThatThrownBy(() -> service.start(25L, "LKR", new Topup(new BigDecimal("99.99"), null, null, null), "k5", null))
                .isInstanceOf(InvalidFieldsException.class);
        assertThatThrownBy(() -> service.start(25L, "LKR", new Topup(new BigDecimal("100000.01"), null, null, null), "k5", null))
                .isInstanceOf(InvalidFieldsException.class);
        when(wallets.list(25L)).thenReturn(List.of(new Balance(1L, "LKR", new BigDecimal("50"), BigDecimal.ZERO, BigDecimal.ZERO, "ACTIVE", "GENIE_SANDBOX")));
        assertThatThrownBy(() -> service.start(25L, "LKR", new Topup(new BigDecimal("500"), null, null, null), "k6", null))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("WALLET_FUNDING_MISMATCH");
        when(wallets.list(25L)).thenReturn(List.of(new Balance(1L, "LKR", BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "FROZEN", "GENIE")));
        assertThatThrownBy(() -> service.start(25L, "LKR", new Topup(new BigDecimal("500"), null, null, null), "k7", null))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("WALLET_NOT_ACTIVE");
        verify(genie, never()).topupCheckout(any(), any(), any(), any(), anyBoolean(), any(), any());
    }

    @Test void abandonedPageFailsAfterExpiryAndALateConfirmationIsStillCredited() {
        when(genie.topupCheckout(any(), any(), any(), any(), anyBoolean(), any(), any())).thenReturn(tx("tx5", "INITIATED", 50000, 70L));
        service.start(25L, "LKR", new Topup(new BigDecimal("500"), null, null, null), "k8", null);
        when(genie.fetch("tx5")).thenReturn(tx("tx5", "INITIATED", 50000, 70L));
        service.settle(70L);
        assertThat(saved.get(70L).getStatus()).isEqualTo("PENDING");
        saved.get(70L).setExpiresAt(Instant.now().minusSeconds(3600));
        service.settle(70L);
        assertThat(saved.get(70L).getStatus()).isEqualTo("FAILED");
        when(genie.fetch("tx5")).thenReturn(tx("tx5", "CONFIRMED", 50000, 70L));
        service.genieNotification("tx5");
        assertThat(saved.get(70L).getStatus()).isEqualTo("SUCCEEDED");
    }

    @Test void blockedCreditStaysPendingAndIsAudited() {
        when(genie.topupCheckout(any(), any(), any(), any(), anyBoolean(), any(), any())).thenReturn(tx("tx6", "INITIATED", 50000, 70L));
        service.start(25L, "LKR", new Topup(new BigDecimal("500"), null, null, null), "k9", null);
        when(genie.fetch("tx6")).thenReturn(tx("tx6", "CONFIRMED", 50000, 70L));
        doThrow(new ConflictException("Wallet is not active")).when(wallets).cardTopup(any(), any(), any(), any(), any(), any());
        assertThat(service.refresh(25L, 70L).status()).isEqualTo("PENDING");
        verify(audit).record(isNull(), eq("WALLET_TOPUP_CREDIT_BLOCKED"), eq("GATEWAY_INTENT"), eq(70L), isNull(), any());
    }
}

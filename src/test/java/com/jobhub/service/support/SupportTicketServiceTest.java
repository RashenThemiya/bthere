package com.jobhub.service.support;

import com.jobhub.dto.support.SupportApi.*;
import com.jobhub.entity.customer.Customer;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.provider.ServiceProvider;
import com.jobhub.entity.support.SupportTicket;
import com.jobhub.exception.*;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.repository.support.SupportTicketMessageRepository;
import com.jobhub.repository.support.SupportTicketRepository;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.provider.ProviderMarketLookupService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SupportTicketServiceTest {
    @Mock SupportTicketRepository tickets;
    @Mock SupportTicketMessageRepository messages;
    @Mock JobRepository jobs;
    @Mock CustomerRepository customers;
    @Mock ServiceProviderRepository providers;
    @Mock ProviderMarketLookupService providerMarkets;
    @InjectMocks SupportTicketService service;

    AuthenticatedUser provider = new AuthenticatedUser(8L, "p", null, "ACTIVE", List.of("SERVICE_PROVIDER"), 1L);
    AuthenticatedUser customer = new AuthenticatedUser(5L, "c", null, "ACTIVE", List.of("CUSTOMER"), 2L);

    @BeforeEach
    void setUp() {
        when(tickets.saveAndFlush(any())).thenAnswer(i -> { SupportTicket t = i.getArgument(0); t.setTicketId(42L); return t; });
        when(tickets.save(any())).thenAnswer(i -> i.getArgument(0));
        ServiceProvider p = new ServiceProvider(); p.setServiceProviderId(14L);
        when(providers.findByUserId(8L)).thenReturn(Optional.of(p));
        Customer c = new Customer(); c.setCustomerId(3L);
        when(customers.findByUserId(5L)).thenReturn(Optional.of(c));
        Job job = new Job(); job.setJobId(70L); job.setCustomerId(3L); job.setMarketId(1L);
        when(jobs.findById(70L)).thenReturn(Optional.of(job));
        when(providerMarkets.findActiveMarketId(8L)).thenReturn(1L);
    }

    @Test
    void providerCreatesTicketForATeamBooking() {
        when(jobs.providerCanView(eq(70L), eq(14L), any())).thenReturn(true);
        Ticket t = service.create(provider, new NewTicket("payout", " Missing payout ", "Hello", 70L), null);
        assertThat(t.reference()).isEqualTo("SR-000042");
        assertThat(t.category()).isEqualTo("PAYOUT");
        assertThat(t.subject()).isEqualTo("Missing payout");
        assertThat(t.audience()).isEqualTo("SERVICE_PROVIDER");
        assertThat(t.marketId()).isEqualTo(1L);
        assertThat(t.status()).isEqualTo("OPEN");
        verify(messages).save(any());
    }

    @Test
    void bookingOfSomeoneElseIsRejectedTheSameAsMissing() {
        when(jobs.providerCanView(eq(70L), eq(14L), any())).thenReturn(false);
        assertThatThrownBy(() -> service.create(provider, new NewTicket("BOOKING", "Late", "Hi", 70L), null))
                .isInstanceOfSatisfying(InvalidFieldsException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("BOOKING_NOT_ACCESSIBLE");
                    assertThat(e.getErrors()).containsKey("bookingId");
                });
        assertThatThrownBy(() -> service.create(provider, new NewTicket("BOOKING", "Late", "Hi", 71L), null))
                .extracting("code").isEqualTo("BOOKING_NOT_ACCESSIBLE");
        verify(tickets, never()).saveAndFlush(any());
        // A customer's own booking is accepted.
        assertThat(service.create(customer, new NewTicket("BOOKING", "Late", "Hi", 70L), null).bookingId()).isEqualTo(70L);
    }

    @Test
    void categoryRateLimitAndIdempotency() {
        assertThatThrownBy(() -> service.create(customer, new NewTicket("BILLING", "Subject", "Hi", null), null))
                .extracting("code").isEqualTo("INVALID_SUPPORT_CATEGORY");
        when(tickets.countByUserIdAndCreatedAtAfter(eq(5L), any())).thenReturn(5L);
        assertThatThrownBy(() -> service.create(customer, new NewTicket("OTHER", "Subject", "Hi", null), null))
                .isInstanceOf(TooManyRequestsException.class).extracting("code").isEqualTo("SUPPORT_TICKET_RATE_LIMITED");

        SupportTicket existing = ticket("OPEN"); existing.setCategory("OTHER"); existing.setSubject("Subject");
        when(tickets.findByUserIdAndIdempotencyKey(5L, "k1")).thenReturn(Optional.of(existing));
        assertThat(service.create(customer, new NewTicket("OTHER", "Subject", "Hi", null), "k1").ticketId()).isEqualTo(42L);
        assertThatThrownBy(() -> service.create(customer, new NewTicket("OTHER", "Different", "Hi", null), "k1"))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void listPagesWithFilterBoundCursor() {
        SupportTicket a = ticket("OPEN"); a.setTicketId(9L);
        SupportTicket b = ticket("OPEN"); b.setTicketId(8L);
        when(tickets.findPage(eq(5L), eq(List.of("OPEN")), eq(Long.MAX_VALUE), any(Pageable.class))).thenReturn(List.of(a, b));
        TicketPage page = service.list(5L, List.of("open"), 1, null);
        assertThat(page.items()).hasSize(1);
        assertThat(page.hasMore()).isTrue();
        assertThatThrownBy(() -> service.list(5L, List.of("CLOSED"), 1, page.nextCursor()))
                .extracting("code").isEqualTo("CURSOR_FILTER_MISMATCH");
        assertThatThrownBy(() -> service.list(5L, null, 1, "garbage")).extracting("code").isEqualTo("INVALID_CURSOR");
        assertThatThrownBy(() -> service.list(5L, List.of("DONE"), 1, null)).extracting("code").isEqualTo("INVALID_STATUS");
        service.list(5L, List.of("OPEN"), 1, page.nextCursor());
        verify(tickets).findPage(eq(5L), eq(List.of("OPEN")), eq(9L), any(Pageable.class));
    }

    @Test
    void otherUsersTicketIs404() {
        when(tickets.findByTicketIdAndUserId(42L, 5L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(5L, 42L)).isInstanceOf(ResourceNotFoundException.class)
                .extracting("code").isEqualTo("TICKET_NOT_FOUND");
    }

    @Test
    void userReplyReopensAndClosedTicketRejectsReplies() {
        SupportTicket t = ticket("AWAITING_USER"); t.setUnreadReplies(2);
        when(tickets.findByTicketIdAndUserId(42L, 5L)).thenReturn(Optional.of(t));
        when(tickets.lockById(42L)).thenReturn(Optional.of(t));
        Ticket after = service.reply(5L, 42L, new NewMessage("Thanks, still broken"));
        assertThat(after.status()).isEqualTo("OPEN");
        assertThat(t.getLastMessageBy()).isEqualTo("USER");
        assertThat(t.getUnreadReplies()).isZero();

        service.close(5L, 42L);
        assertThat(t.getStatus()).isEqualTo("CLOSED");
        assertThatThrownBy(() -> service.reply(5L, 42L, new NewMessage("Hello?")))
                .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("TICKET_CLOSED");
    }

    @Test
    void adminReplyCountsAsUnreadForTheUser() {
        SupportTicket t = ticket("OPEN");
        when(tickets.lockById(42L)).thenReturn(Optional.of(t));
        AdminTicket after = service.adminReply(1L, 42L, new AdminReply("We are checking", null));
        assertThat(after.status()).isEqualTo("AWAITING_USER");
        assertThat(t.getUnreadReplies()).isEqualTo(1);
        assertThat(t.getLastMessageBy()).isEqualTo("SUPPORT");
        service.adminReply(1L, 42L, new AdminReply("Fixed", "RESOLVED"));
        assertThat(t.getResolvedAt()).isNotNull();
    }

    private SupportTicket ticket(String status) {
        SupportTicket t = new SupportTicket(); t.setTicketId(42L); t.setUserId(5L); t.setStatus(status);
        t.setAudience("CUSTOMER"); t.setCategory("OTHER"); t.setSubject("S"); t.setLastMessageAt(LocalDateTime.now());
        t.setLastMessageBy("USER");
        return t;
    }
}

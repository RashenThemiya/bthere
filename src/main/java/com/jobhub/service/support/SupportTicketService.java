package com.jobhub.service.support;

import com.jobhub.dto.support.SupportApi.*;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.support.SupportTicket;
import com.jobhub.entity.support.SupportTicketMessage;
import com.jobhub.exception.*;
import com.jobhub.repository.account.AccountDeletionQueries;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.repository.provider.ServiceProviderRepository;
import com.jobhub.repository.support.SupportTicketMessageRepository;
import com.jobhub.repository.support.SupportTicketRepository;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.provider.ProviderMarketLookupService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * Support requests. The owner always comes from the token: a user sees and changes only their own tickets
 * (anything else is 404). A booking reference must be a booking the user is the customer of, or the primary
 * provider / an active team member of.
 */
@Service
@RequiredArgsConstructor
public class SupportTicketService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.engagement.BusinessNotices notices;
    public static final List<String> STATUSES = List.of("OPEN", "IN_PROGRESS", "AWAITING_USER", "RESOLVED", "CLOSED");
    static final int MAX_PER_HOUR = 5;
    static final int DEFAULT_LIMIT = 20, MAX_LIMIT = 50;
    private static final String CURSOR_PREFIX = "s1.";

    private final SupportTicketRepository tickets;
    private final SupportTicketMessageRepository messages;
    private final JobRepository jobs;
    private final CustomerRepository customers;
    private final ServiceProviderRepository providers;
    private final ProviderMarketLookupService providerMarkets;

    @Transactional
    public Ticket create(AuthenticatedUser user, NewTicket in, String idempotencyKey) {
        String key = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.trim();
        if (key != null && key.length() > 100) throw new InvalidInputException("Idempotency-Key must not exceed 100 characters", "INVALID_IDEMPOTENCY_KEY");
        String category = in.category().trim().toUpperCase(Locale.ROOT);
        if (!HelpCenterService.validCategory(category)) {
            throw new InvalidFieldsException("Unknown support category", "INVALID_SUPPORT_CATEGORY", Map.of("category", "Unknown support category"));
        }
        String subject = in.subject().trim();
        if (key != null) {
            Optional<SupportTicket> existing = tickets.findByUserIdAndIdempotencyKey(user.id(), key);
            if (existing.isPresent()) {
                SupportTicket t = existing.get();
                if (!t.getCategory().equals(category) || !t.getSubject().equals(subject) || !Objects.equals(t.getBookingId(), in.bookingId())) {
                    throw new ConflictException("Idempotency-Key was already used for a different request", "IDEMPOTENCY_KEY_REUSED");
                }
                return ticket(t, false);
            }
        }
        if (tickets.countByUserIdAndCreatedAtAfter(user.id(), LocalDateTime.now().minusHours(1)) >= MAX_PER_HOUR) {
            throw new TooManyRequestsException("Too many support requests; try again later", 3600, "SUPPORT_TICKET_RATE_LIMITED");
        }
        String audience = SupportAudience.resolve(user.roles(), null);
        Long marketId = null;
        if (in.bookingId() != null) {
            Job job = accessibleBooking(user.id(), audience, in.bookingId());
            marketId = job.getMarketId();
        } else if (SupportAudience.PROVIDER.equals(audience)) {
            marketId = providerMarkets.findActiveMarketId(user.id());
        }
        LocalDateTime now = LocalDateTime.now();
        SupportTicket t = new SupportTicket();
        t.setUserId(user.id());
        t.setAudience(audience);
        t.setMarketId(marketId);
        t.setCategory(category);
        t.setSubject(subject);
        t.setBookingId(in.bookingId());
        t.setStatus("OPEN");
        t.setIdempotencyKey(key);
        t.setLastMessageAt(now);
        t.setLastMessageBy("USER");
        t = tickets.saveAndFlush(t);
        addMessage(t.getTicketId(), "USER", user.id(), in.message());
        return ticket(t, false);
    }

    @Transactional(readOnly = true)
    public TicketPage list(Long userId, List<String> statusParam, Integer limitParam, String cursor) {
        List<String> statuses = statuses(statusParam);
        int limit = limitParam == null ? DEFAULT_LIMIT : limitParam;
        if (limit < 1 || limit > MAX_LIMIT) throw new InvalidInputException("limit must be between 1 and " + MAX_LIMIT, "INVALID_LIMIT");
        String filterKey = String.join(",", new TreeSet<>(statuses));
        long beforeId = cursor == null || cursor.isBlank() ? Long.MAX_VALUE : decode(cursor, filterKey);
        List<SupportTicket> rows = tickets.findPage(userId, statuses, beforeId, PageRequest.of(0, limit + 1));
        boolean more = rows.size() > limit;
        if (more) rows = rows.subList(0, limit);
        String next = more ? encode(rows.get(rows.size() - 1).getTicketId(), filterKey) : null;
        return new TicketPage(rows.stream().map(SupportTicketService::summary).toList(), next, more);
    }

    /** Opening a ticket marks its support replies as read. */
    @Transactional
    public Ticket get(Long userId, Long ticketId) {
        SupportTicket t = owned(userId, ticketId);
        if (t.getUnreadReplies() > 0) {
            tickets.markRead(ticketId);
            t = owned(userId, ticketId);
        }
        return ticket(t, true);
    }

    @Transactional
    public Ticket reply(Long userId, Long ticketId, NewMessage in) {
        owned(userId, ticketId);
        SupportTicket t = tickets.lockById(ticketId).orElseThrow();
        if ("CLOSED".equals(t.getStatus())) throw new ConflictException("This support request is closed; create a new one", "TICKET_CLOSED");
        addMessage(ticketId, "USER", userId, in.message());
        if (Set.of("AWAITING_USER", "RESOLVED").contains(t.getStatus())) {
            t.setStatus("OPEN");
            t.setResolvedAt(null);
        }
        t.setLastMessageAt(LocalDateTime.now());
        t.setLastMessageBy("USER");
        t.setUnreadReplies(0);
        return ticket(tickets.save(t), true);
    }

    /** Idempotent: closing a closed ticket returns it unchanged. */
    @Transactional
    public Ticket close(Long userId, Long ticketId) {
        owned(userId, ticketId);
        SupportTicket t = tickets.lockById(ticketId).orElseThrow();
        if (!"CLOSED".equals(t.getStatus())) {
            t.setStatus("CLOSED");
            t.setClosedAt(LocalDateTime.now());
            t = tickets.save(t);
        }
        return ticket(t, true);
    }

    // ---- admin ----

    @Transactional(readOnly = true)
    public Page<AdminTicket> adminList(List<String> statusParam, String audience, Long marketId, Long userId, int page, int size) {
        String a = audience == null || audience.isBlank() ? null : audience.trim().toUpperCase(Locale.ROOT);
        return tickets.adminSearch(statuses(statusParam), a, marketId, userId, PageRequest.of(page, size))
                .map(t -> admin(t, List.of()));
    }

    @Transactional(readOnly = true)
    public AdminTicket adminGet(Long ticketId) {
        SupportTicket t = tickets.findById(ticketId).orElseThrow(SupportTicketService::notFound);
        return admin(t, messages.findAllByTicketIdOrderByMessageIdAsc(ticketId));
    }

    @Transactional
    public AdminTicket adminReply(Long adminUserId, Long ticketId, AdminReply in) {
        SupportTicket t = tickets.lockById(ticketId).orElseThrow(SupportTicketService::notFound);
        if ("CLOSED".equals(t.getStatus())) throw new ConflictException("This support request is closed", "TICKET_CLOSED");
        addMessage(ticketId, "SUPPORT", adminUserId, in.message());
        String status = in.status() == null || in.status().isBlank() ? "AWAITING_USER" : in.status();
        setStatus(t, status);
        t.setLastMessageAt(LocalDateTime.now());
        t.setLastMessageBy("SUPPORT");
        t.setUnreadReplies(t.getUnreadReplies() + 1);
        tickets.save(t);
        if(notices!=null)notices.support(t.getUserId(),t.getAudience(),ticketId,"reply:"+ticketId+":"+t.getLastMessageAt(),t.getStatus());
        return admin(t, messages.findAllByTicketIdOrderByMessageIdAsc(ticketId));
    }

    @Transactional
    public AdminTicket adminStatus(Long ticketId, String status) {
        SupportTicket t = tickets.lockById(ticketId).orElseThrow(SupportTicketService::notFound);
        String before=t.getStatus();
        setStatus(t, status);
        tickets.save(t);
        if(notices!=null && !java.util.Objects.equals(before,status))notices.support(t.getUserId(),t.getAudience(),ticketId,"status:"+ticketId+":"+java.time.Instant.now(),status);
        return admin(t, messages.findAllByTicketIdOrderByMessageIdAsc(ticketId));
    }

    private static void setStatus(SupportTicket t, String status) {
        LocalDateTime now = LocalDateTime.now();
        t.setStatus(status);
        t.setResolvedAt("RESOLVED".equals(status) ? now : "CLOSED".equals(status) ? t.getResolvedAt() : null);
        t.setClosedAt("CLOSED".equals(status) ? now : null);
    }

    // ---- helpers ----

    private Job accessibleBooking(Long userId, String audience, Long bookingId) {
        Optional<Job> job = jobs.findById(bookingId);
        boolean ok = job.isPresent() && (SupportAudience.PROVIDER.equals(audience)
                ? providers.findByUserId(userId).map(p -> jobs.providerCanView(bookingId, p.getServiceProviderId(),
                        AccountDeletionQueries.INACTIVE_ASSIGNMENTS)).orElse(false)
                : customers.findByUserId(userId).map(c -> c.getCustomerId().equals(job.get().getCustomerId())).orElse(false));
        if (!ok) {
            String message = "Booking not found in your bookings";
            throw new InvalidFieldsException(message, "BOOKING_NOT_ACCESSIBLE", Map.of("bookingId", message));
        }
        return job.get();
    }

    private void addMessage(Long ticketId, String authorType, Long authorUserId, String body) {
        String text = body == null ? "" : body.trim();
        if (text.isEmpty()) throw new InvalidFieldsException("Message is required", "VALIDATION_FAILED", Map.of("message", "Message is required"));
        SupportTicketMessage m = new SupportTicketMessage();
        m.setTicketId(ticketId);
        m.setAuthorType(authorType);
        m.setAuthorUserId(authorUserId);
        m.setBody(text);
        messages.save(m);
    }

    private SupportTicket owned(Long userId, Long ticketId) {
        return tickets.findByTicketIdAndUserId(ticketId, userId).orElseThrow(SupportTicketService::notFound);
    }

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Support request not found", "TICKET_NOT_FOUND");
    }

    private static List<String> statuses(List<String> param) {
        if (param == null || param.isEmpty()) return STATUSES;
        List<String> out = new ArrayList<>();
        for (String raw : param) {
            for (String part : raw.split(",")) {
                String s = part.trim().toUpperCase(Locale.ROOT);
                if (s.isEmpty()) continue;
                if (!STATUSES.contains(s)) throw new InvalidInputException("Unknown status: " + s, "INVALID_STATUS");
                if (!out.contains(s)) out.add(s);
            }
        }
        return out.isEmpty() ? STATUSES : out;
    }

    private static String encode(long lastId, String filterKey) {
        return CURSOR_PREFIX + Base64.getUrlEncoder().withoutPadding()
                .encodeToString((lastId + "|" + filterKey).getBytes(StandardCharsets.UTF_8));
    }

    private static long decode(String cursor, String filterKey) {
        try {
            if (!cursor.startsWith(CURSOR_PREFIX)) throw new IllegalStateException();
            String raw = new String(Base64.getUrlDecoder().decode(cursor.substring(CURSOR_PREFIX.length())), StandardCharsets.UTF_8);
            int bar = raw.indexOf('|');
            long id = Long.parseLong(raw.substring(0, bar));
            if (!raw.substring(bar + 1).equals(filterKey)) {
                throw new InvalidInputException("cursor belongs to a different status filter; restart from the first page", "CURSOR_FILTER_MISMATCH");
            }
            return id;
        } catch (InvalidInputException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new InvalidInputException("cursor is invalid", "INVALID_CURSOR");
        }
    }

    static String reference(Long ticketId) {
        return String.format(Locale.ROOT, "SR-%06d", ticketId);
    }

    private static TicketSummary summary(SupportTicket t) {
        return new TicketSummary(t.getTicketId(), reference(t.getTicketId()), t.getCategory(), t.getSubject(), t.getStatus(),
                t.getBookingId(), instant(t.getCreatedAt()), instant(t.getLastMessageAt()), t.getLastMessageBy(), t.getUnreadReplies());
    }

    private Ticket ticket(SupportTicket t, boolean withMessages) {
        List<Message> list = messages.findAllByTicketIdOrderByMessageIdAsc(t.getTicketId()).stream()
                .map(m -> new Message(m.getMessageId(), m.getAuthorType(), m.getBody(), instant(m.getCreatedAt()))).toList();
        return new Ticket(t.getTicketId(), reference(t.getTicketId()), t.getAudience(), t.getMarketId(), t.getCategory(),
                t.getSubject(), t.getStatus(), t.getBookingId(), instant(t.getCreatedAt()), instant(t.getLastMessageAt()),
                instant(t.getResolvedAt()), instant(t.getClosedAt()), !"CLOSED".equals(t.getStatus()), list);
    }

    private static AdminTicket admin(SupportTicket t, List<SupportTicketMessage> list) {
        return new AdminTicket(t.getTicketId(), reference(t.getTicketId()), t.getUserId(), t.getAudience(), t.getMarketId(),
                t.getCategory(), t.getSubject(), t.getStatus(), t.getBookingId(), instant(t.getCreatedAt()),
                instant(t.getLastMessageAt()), t.getLastMessageBy(), instant(t.getResolvedAt()), instant(t.getClosedAt()),
                list.stream().map(m -> new AdminMessage(m.getMessageId(), m.getAuthorType(), m.getAuthorUserId(), m.getBody(),
                        instant(m.getCreatedAt()))).toList());
    }

    private static Instant instant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZoneId.systemDefault()).toInstant();
    }
}

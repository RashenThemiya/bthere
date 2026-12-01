package com.jobhub.service.finance;

import com.jobhub.dto.customer.GatewayApi;
import com.jobhub.dto.customer.WalletActivityApi.*;
import com.jobhub.entity.finance.GatewayIntent;
import com.jobhub.entity.finance.PaymentInstrument;
import com.jobhub.entity.finance.Wallet;
import com.jobhub.entity.finance.WalletOperation;
import com.jobhub.entity.job.Job;
import com.jobhub.exception.InvalidInputException;
import com.jobhub.repository.finance.PaymentInstrumentRepository;
import com.jobhub.repository.finance.WalletActivityQueries;
import com.jobhub.repository.finance.WalletActivityQueries.After;
import com.jobhub.repository.finance.WalletRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.repository.provider.ServiceOptionRepository;
import com.jobhub.repository.provider.ServiceProviderTypeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Unified, server-authoritative wallet activity: gateway top-ups/withdrawals (one row per payment intent, whatever
 * its ledger postings) plus every other posted ledger operation that touched this wallet (earnings, penalties,
 * booking holds/refunds). Read-only.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class WalletActivityService {
    static final int DEFAULT_LIMIT = 20, MAX_LIMIT = 100;
    static final String CURSOR_PREFIX = "w1.";
    static final String INVALID_FILTER = "INVALID_ACTIVITY_FILTER";
    static final String CURSOR_MISMATCH = "CURSOR_FILTER_MISMATCH";

    public static final String PENDING = "PENDING", COMPLETED = "COMPLETED", FAILED = "FAILED", REFUNDED = "REFUNDED";
    static final List<String> STATUSES = List.of(PENDING, COMPLETED, FAILED, REFUNDED);
    static final Map<String, String> INTENT_STATUS = Map.of(PENDING, "PENDING", COMPLETED, "SUCCEEDED",
            FAILED, "FAILED", REFUNDED, "REFUNDED");

    public static final String EARNING = "EARNING", TOPUP = "TOPUP", WITHDRAWAL = "WITHDRAWAL", PENALTY = "PENALTY",
            PENALTY_REVERSAL = "PENALTY_REVERSAL", COMPENSATION = "COMPENSATION", BOOKING_PAYMENT = "BOOKING_PAYMENT",
            BOOKING_REFUND = "BOOKING_REFUND", BOOKING_HOLD = "BOOKING_HOLD", BOOKING_HOLD_RELEASE = "BOOKING_HOLD_RELEASE",
            OTHER = "OTHER";
    static final List<String> TYPES = List.of(EARNING, TOPUP, WITHDRAWAL, PENALTY, PENALTY_REVERSAL, COMPENSATION,
            BOOKING_PAYMENT, BOOKING_REFUND, BOOKING_HOLD, BOOKING_HOLD_RELEASE, OTHER);
    static final Set<String> INTENT_TYPES = Set.of(TOPUP, WITHDRAWAL);

    static final Set<String> SETTLE_TYPES = Set.of("CARD_BOOKING_SETTLE", "WALLET_BOOKING_SETTLE", "BOOKING_SETTLE");
    static final Set<String> CANCEL_TYPES = Set.of("CARD_BOOKING_CANCEL", "WALLET_BOOKING_CANCEL");
    static final Set<String> KNOWN_TYPES;
    static {
        Set<String> known = new HashSet<>(SETTLE_TYPES);
        known.addAll(CANCEL_TYPES);
        known.addAll(Set.of("PROVIDER_PENALTY", "PROVIDER_PENALTY_WAIVE", "BOOKING_RESERVE", "BOOKING_RELEASE"));
        KNOWN_TYPES = Collections.unmodifiableSet(known);
    }
    /** Ledger effects a gateway intent can post; their operation keys are GATEWAY:{intentId}:{effect}. */
    static final List<String> GATEWAY_EFFECTS = List.of("TOPUP", "TOPUP_REFUND", "WITHDRAW_RESERVE",
            "WITHDRAW_SUCCESS", "WITHDRAW_RELEASE");

    private final WalletRepository wallets;
    private final WalletService walletService;
    private final WalletActivityQueries queries;
    private final PaymentInstrumentRepository instruments;
    private final BankAccountService bankAccounts;
    private final JobRepository jobs;
    private final ServiceOptionRepository options;
    private final ServiceProviderTypeRepository serviceTypes;

    public Page list(Long userId, String currencyCode, List<String> statusFilter, List<String> typeFilter,
                     Integer limit, String cursor) {
        String currency = WalletService.currency(currencyCode);
        Set<String> statuses = parse(statusFilter, STATUSES, "status");
        Set<String> types = parse(typeFilter, TYPES, "type");
        int size = limit == null ? DEFAULT_LIMIT : limit;
        if (size < 1 || size > MAX_LIMIT) throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT);
        String filterKey = currency + "|" + String.join(",", new TreeSet<>(statuses)) + "|" + String.join(",", new TreeSet<>(types));
        After after = parseCursor(cursor, filterKey);

        Wallet wallet = wallets.findByUserIdAndCurrencyCode(userId, currency).orElse(null);
        if (wallet == null) return new Page(List.of(), null, null, 0, Instant.now());

        List<Row> rows = new ArrayList<>();
        Set<String> purposes = types.stream().filter(INTENT_TYPES::contains).collect(Collectors.toSet());
        Set<String> intentStatuses = statuses.stream().map(INTENT_STATUS::get).collect(Collectors.toSet());
        if (!purposes.isEmpty()) {
            queries.intents(userId, currency, purposes, intentStatuses, after, size + 1)
                    .forEach(i -> rows.add(new Row(i.getCreatedAt(), WalletActivityQueries.INTENT_RANK, i.getIntentId(), i, null)));
        }
        Set<String> operationTypes = new LinkedHashSet<>(types);
        operationTypes.removeAll(INTENT_TYPES);
        if (statuses.contains(COMPLETED) && !operationTypes.isEmpty()) {
            Map<String, Object> params = new HashMap<>();
            String clause = operationTypes.size() == TYPES.size() - INTENT_TYPES.size() ? null
                    : typeClause(operationTypes, userId, params);
            queries.operations(wallet.getWalletId(), clause, params, after, size + 1)
                    .forEach(o -> rows.add(new Row(o.getCreatedAt(), WalletActivityQueries.OPERATION_RANK, o.getOperationId(), null, o)));
        }
        rows.sort(ORDER);
        boolean more = rows.size() > size;
        List<Row> page = more ? rows.subList(0, size) : rows;
        String next = more ? cursor(page.get(page.size() - 1), filterKey) : null;
        long pending = queries.pendingIntents(userId, currency, INTENT_TYPES);
        return new Page(items(userId, wallet, page), next, walletService.get(userId, currency), pending, Instant.now());
    }

    // ---------- building items (fixed number of batched queries per page) ----------

    private List<Item> items(Long userId, Wallet wallet, List<Row> page) {
        if (page.isEmpty()) return List.of();
        List<GatewayIntent> intents = page.stream().map(Row::intent).filter(Objects::nonNull).toList();
        List<WalletOperation> ops = page.stream().map(Row::operation).filter(Objects::nonNull).toList();

        Map<Long, List<WalletOperation>> intentOps = new HashMap<>();
        List<String> keys = new ArrayList<>();
        intents.forEach(i -> GATEWAY_EFFECTS.forEach(e -> keys.add(WalletActivityQueries.GATEWAY_KEY_PREFIX + i.getIntentId() + ":" + e)));
        for (WalletOperation op : queries.gatewayOperations(keys)) {
            Long intentId = gatewayIntentId(op.getOperationKey());
            if (intentId != null) intentOps.computeIfAbsent(intentId, k -> new ArrayList<>()).add(op);
        }
        intentOps.values().forEach(list -> list.sort(Comparator.comparing(WalletOperation::getOperationId)));
        Set<Long> ledgerIds = new HashSet<>();
        ops.forEach(o -> ledgerIds.add(o.getOperationId()));
        intentOps.values().forEach(list -> list.forEach(o -> ledgerIds.add(o.getOperationId())));
        Map<Long, Map<String, BigDecimal>> deltas = queries.bucketDeltas(wallet.getWalletId(), ledgerIds);

        Map<Long, PaymentMethod> methods = methods(intents.stream().map(GatewayIntent::getMethodId)
                .filter(Objects::nonNull).distinct().toList());
        Map<Long, Booking> bookings = bookings(ops.stream().map(WalletOperation::getJobId).filter(Objects::nonNull)
                .distinct().toList());

        List<Item> items = new ArrayList<>();
        for (Row row : page) {
            items.add(row.intent() != null
                    ? intentItem(row.intent(), intentOps.getOrDefault(row.intent().getIntentId(), List.of()), deltas, methods)
                    : operationItem(userId, row.operation(), deltas.getOrDefault(row.operation().getOperationId(), Map.of()), bookings));
        }
        return items;
    }

    private Item intentItem(GatewayIntent i, List<WalletOperation> ledger, Map<Long, Map<String, BigDecimal>> deltas,
                            Map<Long, PaymentMethod> methods) {
        Map<String, BigDecimal> changes = new TreeMap<>();
        ledger.forEach(op -> deltas.getOrDefault(op.getOperationId(), Map.of())
                .forEach((bucket, delta) -> changes.merge(bucket, delta, BigDecimal::add)));
        String status = publicIntentStatus(i.getStatus());
        List<String> actions = new ArrayList<>();
        if (PENDING.equals(status)) actions.add("CHECK_STATUS");
        PaymentMethod method = i.getMethodId() == null ? null
                : methods.getOrDefault(i.getMethodId(), new PaymentMethod(i.getMethodId(), null, null, null, null, null));
        return new Item("intent:" + i.getIntentId(), i.getPurpose(), status, i.getStatus(),
                "WITHDRAWAL".equals(i.getPurpose()) ? "DEBIT" : "CREDIT", money(i.getAmount()), i.getCurrencyCode(),
                instant(i.getCreatedAt()), instant(i.getUpdatedAt() == null ? i.getCreatedAt() : i.getUpdatedAt()),
                i.getIntentId(), null, ledger.stream().map(WalletOperation::getOperationId).toList(), i.getJobId(),
                bucketChanges(changes), method, null, null, actions, "/api/v1/me/payment-intents/" + i.getIntentId());
    }

    private Item operationItem(Long userId, WalletOperation o, Map<String, BigDecimal> changes, Map<Long, Booking> bookings) {
        String type = classify(o, userId);
        BigDecimal net = changes.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        String direction = net.signum() > 0 ? "CREDIT" : net.signum() < 0 ? "DEBIT" : "NONE";
        BigDecimal amount = net.signum() == 0 ? money(o.getAmount()) : money(net.abs());
        Booking booking = o.getJobId() == null ? null : bookings.getOrDefault(o.getJobId(), new Booking(o.getJobId(), null, null));
        Earnings earnings = EARNING.equals(type) ? new Earnings(money(o.getAmount()), money(o.getPlatformFee()),
                money(o.getProviderEarnings()), money(net.max(BigDecimal.ZERO))) : null;
        List<String> actions = o.getJobId() == null ? List.of() : List.of("VIEW_BOOKING");
        Instant at = instant(o.getCreatedAt());
        return new Item("operation:" + o.getOperationId(), type, COMPLETED, o.getStatus(), direction, amount,
                o.getCurrencyCode(), at, at, null, o.getOperationId(), List.of(o.getOperationId()), o.getJobId(),
                bucketChanges(changes), null, booking, earnings, actions, null);
    }

    private Map<Long, PaymentMethod> methods(List<Long> ids) {
        Map<Long, PaymentMethod> result = new HashMap<>();
        if (ids.isEmpty()) return result;
        List<PaymentInstrument> rows = instruments.findAllByMethodIdIn(ids);
        List<PaymentInstrument> bank = rows.stream().filter(m -> BankAccountService.PROVIDER.equals(m.getProvider())).toList();
        Map<Long, GatewayApi.Method> bankMethods = new HashMap<>();
        bankAccounts.methods(bank).forEach(m -> bankMethods.put(m.methodId(), m));
        for (PaymentInstrument m : rows) {
            var summary = bankMethods.containsKey(m.getMethodId()) ? bankMethods.get(m.getMethodId()).bankAccount() : null;
            result.put(m.getMethodId(), new PaymentMethod(m.getMethodId(), m.getType(), m.getDisplayLabel(), m.getBrand(),
                    summary == null ? null : summary.bankName(), summary == null ? null : summary.maskedAccountNumber()));
        }
        return result;
    }

    private Map<Long, Booking> bookings(List<Long> jobIds) {
        Map<Long, Booking> result = new HashMap<>();
        if (jobIds.isEmpty()) return result;
        List<Job> list = jobs.findAllById(jobIds);
        Map<Long, String> optionNames = new HashMap<>();
        options.findAllById(list.stream().map(Job::getServiceOptionId).filter(Objects::nonNull).distinct().toList())
                .forEach(o -> optionNames.put(o.getOptionId(), o.getName()));
        Map<Long, String> serviceNames = new HashMap<>();
        serviceTypes.findAllById(list.stream().map(Job::getServiceProviderTypeId).filter(Objects::nonNull).distinct().toList())
                .forEach(t -> serviceNames.put(t.getServiceProviderTypeId(), t.getName()));
        list.forEach(j -> result.put(j.getJobId(), new Booking(j.getJobId(), serviceNames.get(j.getServiceProviderTypeId()),
                optionNames.get(j.getServiceOptionId()))));
        return result;
    }

    // ---------- classification ----------

    /** Type of a ledger operation from this wallet owner's point of view. */
    static String classify(WalletOperation o, Long userId) {
        boolean mine = userId.equals(o.getOwnerUserId());
        String type = o.getType() == null ? "" : o.getType();
        if (SETTLE_TYPES.contains(type)) return mine ? BOOKING_PAYMENT : EARNING;
        if (CANCEL_TYPES.contains(type)) return mine ? BOOKING_REFUND : EARNING;
        return switch (type) {
            case "PROVIDER_PENALTY" -> mine ? PENALTY : COMPENSATION;
            case "PROVIDER_PENALTY_WAIVE" -> PENALTY_REVERSAL;
            case "BOOKING_RESERVE" -> BOOKING_HOLD;
            case "BOOKING_RELEASE" -> BOOKING_HOLD_RELEASE;
            default -> OTHER;
        };
    }

    /** The same classification as {@link #classify}, as a JPQL condition on alias o. */
    static String typeClause(Set<String> types, Long userId, Map<String, Object> params) {
        List<String> parts = new ArrayList<>();
        String notMine = "(o.ownerUserId is null or o.ownerUserId <> :me)";
        for (String type : types) {
            switch (type) {
                case EARNING -> { parts.add("(o.type in :settleCancelTypes and " + notMine + ")");
                    params.put("settleCancelTypes", union(SETTLE_TYPES, CANCEL_TYPES)); params.put("me", userId); }
                case BOOKING_PAYMENT -> { parts.add("(o.type in :settleTypes and o.ownerUserId = :me)");
                    params.put("settleTypes", SETTLE_TYPES); params.put("me", userId); }
                case BOOKING_REFUND -> { parts.add("(o.type in :cancelTypes and o.ownerUserId = :me)");
                    params.put("cancelTypes", CANCEL_TYPES); params.put("me", userId); }
                case PENALTY -> { parts.add("(o.type = 'PROVIDER_PENALTY' and o.ownerUserId = :me)"); params.put("me", userId); }
                case COMPENSATION -> { parts.add("(o.type = 'PROVIDER_PENALTY' and " + notMine + ")"); params.put("me", userId); }
                case PENALTY_REVERSAL -> parts.add("o.type = 'PROVIDER_PENALTY_WAIVE'");
                case BOOKING_HOLD -> parts.add("o.type = 'BOOKING_RESERVE'");
                case BOOKING_HOLD_RELEASE -> parts.add("o.type = 'BOOKING_RELEASE'");
                case OTHER -> { parts.add("(o.type is null or o.type not in :knownTypes)"); params.put("knownTypes", KNOWN_TYPES); }
                default -> { }
            }
        }
        return String.join(" or ", parts);
    }

    static String publicIntentStatus(String raw) {
        return switch (raw == null ? "" : raw) {
            case "SUCCEEDED" -> COMPLETED;
            case "FAILED" -> FAILED;
            case "REFUNDED" -> REFUNDED;
            default -> PENDING;
        };
    }

    // ---------- filters, cursor, formatting ----------

    private static Set<String> parse(List<String> raw, List<String> allowed, String name) {
        Set<String> selected = new LinkedHashSet<>();
        if (raw != null) {
            for (String value : raw) {
                if (value == null) continue;
                for (String part : value.split(",")) {
                    if (part.isBlank()) continue;
                    String v = part.trim().toUpperCase(Locale.ROOT);
                    if ("ALL".equals(v)) return new LinkedHashSet<>(allowed);
                    if (!allowed.contains(v)) {
                        throw new InvalidInputException(name + " must be ALL or one of " + String.join(", ", allowed), INVALID_FILTER);
                    }
                    selected.add(v);
                }
            }
        }
        return selected.isEmpty() ? new LinkedHashSet<>(allowed) : selected;
    }

    private static String cursor(Row last, String filterKey) {
        String raw = last.createdAt() + "|" + last.rank() + "|" + last.id() + "|" + filterKey;
        return CURSOR_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static After parseCursor(String cursor, String filterKey) {
        if (cursor == null || cursor.isBlank()) return null;
        String value = cursor.trim();
        if (!value.startsWith(CURSOR_PREFIX)) throw new IllegalArgumentException("Invalid cursor");
        String[] parts;
        try {
            parts = new String(Base64.getUrlDecoder().decode(value.substring(CURSOR_PREFIX.length())), StandardCharsets.UTF_8)
                    .split("\\|", 4);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid cursor");
        }
        if (parts.length != 4) throw new IllegalArgumentException("Invalid cursor");
        if (!parts[3].equals(filterKey)) {
            throw new InvalidInputException("cursor was issued for a different currency, status or type filter; "
                    + "send the same filters or restart without a cursor", CURSOR_MISMATCH);
        }
        try {
            return new After(LocalDateTime.parse(parts[0]), Integer.parseInt(parts[1]), Long.parseLong(parts[2]));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid cursor");
        }
    }

    private static List<BucketChange> bucketChanges(Map<String, BigDecimal> changes) {
        List<BucketChange> list = new ArrayList<>();
        new TreeMap<>(changes).forEach((bucket, delta) -> {
            if (delta != null && delta.signum() != 0) list.add(new BucketChange(bucket, money(delta)));
        });
        return list;
    }

    /** Exact value at 2 decimals (LKR) when that loses nothing; otherwise the exact stored value. */
    static BigDecimal money(BigDecimal value) {
        if (value == null) return null;
        try {
            return value.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            return value.stripTrailingZeros();
        }
    }

    private static Long gatewayIntentId(String key) {
        if (key == null || !key.startsWith(WalletActivityQueries.GATEWAY_KEY_PREFIX)) return null;
        String[] parts = key.split(":");
        try {
            return parts.length == 3 ? Long.parseLong(parts[1]) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Created/updated timestamps are stored as server-local date-times (same convention as chat). */
    private static Instant instant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZoneId.systemDefault()).toInstant();
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> all = new HashSet<>(a);
        all.addAll(b);
        return all;
    }

    private record Row(LocalDateTime createdAt, int rank, long id, GatewayIntent intent, WalletOperation operation) {}

    private static final Comparator<Row> ORDER = Comparator.comparing(Row::createdAt, Comparator.reverseOrder())
            .thenComparing(Row::rank, Comparator.reverseOrder())
            .thenComparing(Row::id, Comparator.reverseOrder());
}

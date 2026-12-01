package com.jobhub.repository.finance;

import com.jobhub.entity.finance.GatewayIntent;
import com.jobhub.entity.finance.WalletOperation;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Keyset queries behind the wallet activity list. Two sources share one order, (createdAt desc, sourceRank desc,
 * id desc): gateway intents (rank 2) and non-gateway ledger operations that touched the wallet (rank 1). Every filter
 * and the cursor are applied in SQL, so each source returns its own top N and the caller merges them.
 */
@Repository
public class WalletActivityQueries {
    public static final int INTENT_RANK = 2, OPERATION_RANK = 1;
    /** Ledger operations created by gateway intents; they are shown on the intent, never as separate rows. */
    public static final String GATEWAY_KEY_PREFIX = "GATEWAY:";

    private final EntityManager em;

    /** Spring injects its shared, transaction-bound EntityManager (same style as AdminProviderApprovalService). */
    public WalletActivityQueries(EntityManager em) {
        this.em = em;
    }

    /** Position after which to read: the last row of the previous page. */
    public record After(LocalDateTime createdAt, int rank, long id) {}

    public List<GatewayIntent> intents(Long userId, String currency, Collection<String> purposes,
                                       Collection<String> statuses, After after, int limit) {
        StringBuilder q = new StringBuilder("""
                select i from GatewayIntent i
                where i.userId = :userId and i.currencyCode = :currency
                  and i.purpose in :purposes and i.status in :statuses
                """);
        Map<String, Object> params = new HashMap<>(Map.of("userId", userId, "currency", currency,
                "purposes", purposes, "statuses", statuses));
        keyset(q, params, "i.createdAt", "i.intentId", INTENT_RANK, after);
        q.append(" order by i.createdAt desc, i.intentId desc");
        var query = em.createQuery(q.toString(), GatewayIntent.class).setMaxResults(limit);
        params.forEach(query::setParameter);
        return query.getResultList();
    }

    /**
     * typeClause is a JPQL condition on alias "o" (or null for every type); its parameters go in typeParams. Only
     * operations with at least one ledger entry on walletId are returned, so unposted approvals never appear.
     */
    public List<WalletOperation> operations(Long walletId, String typeClause, Map<String, Object> typeParams,
                                            After after, int limit) {
        StringBuilder q = new StringBuilder("""
                select o from WalletOperation o
                where o.operationId in (select e.operationId from WalletLedgerEntry e where e.walletId = :walletId)
                  and o.operationKey not like :gatewayPrefix
                """);
        Map<String, Object> params = new HashMap<>(typeParams);
        params.put("walletId", walletId);
        params.put("gatewayPrefix", GATEWAY_KEY_PREFIX + "%");
        if (typeClause != null) q.append(" and (").append(typeClause).append(")");
        keyset(q, params, "o.createdAt", "o.operationId", OPERATION_RANK, after);
        q.append(" order by o.createdAt desc, o.operationId desc");
        var query = em.createQuery(q.toString(), WalletOperation.class).setMaxResults(limit);
        params.forEach(query::setParameter);
        return query.getResultList();
    }

    /** Ledger operations of the given gateway intents, by their deterministic keys. */
    public List<WalletOperation> gatewayOperations(Collection<String> keys) {
        if (keys.isEmpty()) return List.of();
        return em.createQuery("select o from WalletOperation o where o.operationKey in :keys", WalletOperation.class)
                .setParameter("keys", keys).getResultList();
    }

    /** Net delta per (operation, bucket) on one wallet, for a whole page in one query. */
    public Map<Long, Map<String, BigDecimal>> bucketDeltas(Long walletId, Collection<Long> operationIds) {
        Map<Long, Map<String, BigDecimal>> result = new HashMap<>();
        if (operationIds.isEmpty()) return result;
        List<Object[]> rows = em.createQuery("""
                        select e.operationId, e.bucket, sum(e.delta) from WalletLedgerEntry e
                        where e.walletId = :walletId and e.operationId in :ids
                        group by e.operationId, e.bucket
                        """, Object[].class)
                .setParameter("walletId", walletId).setParameter("ids", operationIds).getResultList();
        for (Object[] row : rows) {
            result.computeIfAbsent((Long) row[0], k -> new TreeMap<>()).put((String) row[1], (BigDecimal) row[2]);
        }
        return result;
    }

    public long pendingIntents(Long userId, String currency, Collection<String> purposes) {
        return em.createQuery("""
                        select count(i) from GatewayIntent i
                        where i.userId = :userId and i.currencyCode = :currency and i.purpose in :purposes
                          and i.status = 'PENDING'
                        """, Long.class)
                .setParameter("userId", userId).setParameter("currency", currency).setParameter("purposes", purposes)
                .getSingleResult();
    }

    /** Rows strictly after the cursor in (createdAt desc, rank desc, id desc) order, for a source of this rank. */
    private static void keyset(StringBuilder q, Map<String, Object> params, String createdAt, String id, int rank,
                               After after) {
        if (after == null) return;
        params.put("afterCreatedAt", after.createdAt());
        if (rank < after.rank()) {
            q.append(" and ").append(createdAt).append(" <= :afterCreatedAt");
        } else if (rank > after.rank()) {
            q.append(" and ").append(createdAt).append(" < :afterCreatedAt");
        } else {
            params.put("afterId", after.id());
            q.append(" and (").append(createdAt).append(" < :afterCreatedAt or (").append(createdAt)
                    .append(" = :afterCreatedAt and ").append(id).append(" < :afterId))");
        }
    }
}

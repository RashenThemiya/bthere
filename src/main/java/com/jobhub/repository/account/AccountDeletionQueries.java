package com.jobhub.repository.account;

import com.jobhub.entity.auth.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

import java.util.Set;

/** Counts behind account-deletion blockers, plus the bulk clean-up statements used when a deletion completes. */
@Repository
public class AccountDeletionQueries {
    /** Booking (job) statuses after which nothing is left to settle. */
    public static final Set<String> FINISHED_BOOKINGS = Set.of("CANCELLED", "COMPLETED", "REJECTED", "EXPIRED", "DECLINED");
    /** Booking-request statuses that no longer need the account (a CONFIRMED request is tracked by its booking). */
    public static final Set<String> FINISHED_REQUESTS = Set.of("CANCELLED", "COMPLETED", "EXPIRED", "DECLINED", "CONFIRMED");
    public static final Set<String> INACTIVE_ASSIGNMENTS = Set.of("CANCELLED", "REMOVED", "DECLINED");

    private final EntityManager em;

    public AccountDeletionQueries(EntityManager em) {
        this.em = em;
    }

    /** Serialises deletion request / completion for one user. */
    public User lockUser(Long userId) {
        return em.find(User.class, userId, LockModeType.PESSIMISTIC_WRITE);
    }

    public long activeCustomerBookings(Long userId) {
        return em.createQuery("""
                        select count(j) from Job j, Customer c
                        where c.userId = :userId and j.customerId = c.customerId and j.jobStatus not in :finished
                        """, Long.class)
                .setParameter("userId", userId).setParameter("finished", FINISHED_BOOKINGS).getSingleResult();
    }

    /** Bookings where the user is the primary provider or an active team member. */
    public long activeProviderBookings(Long userId) {
        return em.createQuery("""
                        select count(j) from Job j, ServiceProvider p
                        where p.userId = :userId and j.jobStatus not in :finished
                          and (j.assignedServiceProviderId = p.serviceProviderId
                               or exists (select a.jobProviderAssignmentId from JobProviderAssignment a
                                          where a.jobId = j.jobId and a.serviceProviderId = p.serviceProviderId
                                            and (a.status is null or a.status not in :inactive)))
                        """, Long.class)
                .setParameter("userId", userId).setParameter("finished", FINISHED_BOOKINGS)
                .setParameter("inactive", INACTIVE_ASSIGNMENTS).getSingleResult();
    }

    public long openBookingRequests(Long userId) {
        return em.createQuery("select count(r) from BookingRequest r where r.userId = :userId and r.status not in :finished", Long.class)
                .setParameter("userId", userId).setParameter("finished", FINISHED_REQUESTS).getSingleResult();
    }

    /** Wallets holding real (non-mock) money in any bucket. */
    public long fundedWallets(Long userId) {
        return em.createQuery("""
                        select count(w) from Wallet w
                        where w.userId = :userId and (w.fundingMode is null or w.fundingMode <> 'MOCK')
                          and (coalesce(w.availableBalance, 0) <> 0 or coalesce(w.pendingBalance, 0) <> 0
                               or coalesce(w.reservedBalance, 0) <> 0)
                        """, Long.class)
                .setParameter("userId", userId).getSingleResult();
    }

    public long pendingPayments(Long userId) {
        return em.createQuery("select count(i) from GatewayIntent i where i.userId = :userId and i.status = 'PENDING'", Long.class)
                .setParameter("userId", userId).getSingleResult();
    }

    public long openNoShowClaims(Long userId) {
        return em.createQuery("""
                        select count(c) from NoShowClaim c
                        where (c.providerUserId = :userId or c.customerUserId = :userId) and c.status = 'PENDING'
                        """, Long.class)
                .setParameter("userId", userId).getSingleResult();
    }

    public long outstandingPenalties(Long userId) {
        return em.createQuery("select count(p) from ProviderPenalty p where p.providerUserId = :userId and p.status = 'OUTSTANDING'", Long.class)
                .setParameter("userId", userId).getSingleResult();
    }

    public void deleteDevices(Long userId) {
        em.createQuery("delete from UserDevice d where d.userId = :userId").setParameter("userId", userId).executeUpdate();
    }
    public void deleteNotifications(Long userId) {
        // The SQL outbox FK cascades only presentation/delivery rows, never business records.
        em.createQuery("delete from Notification n where n.userId=:user").setParameter("user",userId).executeUpdate();
        em.createQuery("delete from NotificationDeduplication n where n.userId=:user").setParameter("user",userId).executeUpdate();
        em.createQuery("delete from UserCommunicationPreference p where p.userId=:user").setParameter("user",userId).executeUpdate();
    }

    public void deleteVerificationTokens(Long userId) {
        em.createQuery("delete from VerificationToken t where t.userId = :userId").setParameter("userId", userId).executeUpdate();
    }

    public java.util.List<com.jobhub.entity.finance.PaymentInstrument> paymentInstruments(Long userId) {
        return em.createQuery("select p from PaymentInstrument p where p.userId = :userId", com.jobhub.entity.finance.PaymentInstrument.class)
                .setParameter("userId", userId).getResultList();
    }
}

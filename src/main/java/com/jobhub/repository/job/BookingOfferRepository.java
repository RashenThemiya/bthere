package com.jobhub.repository.job;

import com.jobhub.entity.job.BookingOffer;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface BookingOfferRepository extends JpaRepository<BookingOffer, Long>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<BookingOffer> {
    List<BookingOffer> findAllByRequestIdOrderByOfferIdAsc(Long requestId);
    /** When each provider's latest booking offer expired (or will). Rows: [providerId, max(expiresAt)]; never offered = no row. */
    @org.springframework.data.jpa.repository.Query("select o.providerId, max(o.expiresAt) from BookingOffer o where o.providerId in :providerIds group by o.providerId")
    List<Object[]> latestOfferExpiries(@org.springframework.data.repository.query.Param("providerIds") java.util.Collection<Long> providerIds);
    List<BookingOffer> findAllByProviderIdAndStatusOrderByOfferIdAsc(Long providerId, String status);
}

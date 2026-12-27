package com.jobhub.service.customer;

import com.jobhub.entity.job.BookingOffer;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Read-only timing facts of a booking offer, shared by REST, FCM and the notification inbox so every channel reports
 * the same values. Nothing here changes an offer's deadline.
 *
 * <ul>
 *   <li>offeredAt: the offer row's creation time (server-local {@code created_at}, read as an instant in the JVM zone,
 *       the same convention the notification inbox uses), truncated to whole milliseconds. It never changes on push
 *       retries.</li>
 *   <li>expiresAt: the stored deadline, unchanged and authoritative.</li>
 *   <li>responseWindowSeconds: expiresAt minus offeredAt, rounded half-up to whole seconds, never negative. It is the
 *       effective window after the deadline was capped to the request's matching deadline.</li>
 * </ul>
 */
public final class OfferTiming {
    private OfferTiming() {}

    public static Instant offeredAt(BookingOffer offer,Instant fallback) {
        Instant at=offer.getCreatedAt()==null?fallback:offer.getCreatedAt().atZone(ZoneId.systemDefault()).toInstant();
        return at==null?null:at.truncatedTo(ChronoUnit.MILLIS);
    }
    public static Long responseWindowSeconds(Instant offeredAt,Instant expiresAt) {
        if(offeredAt==null || expiresAt==null)return null;
        long millis=Duration.between(offeredAt,expiresAt).toMillis();
        return millis<=0?0L:(millis+500)/1000;
    }
    /** Inbox context for a BOOKING_OFFER: ids and times only, never customer details. Null values are left out. */
    public static Map<String,String> context(Instant offeredAt,Instant expiresAt,Long serviceTypeId,Long optionId,Long marketId) {
        var out=new LinkedHashMap<String,String>();
        put(out,"offeredAt",offeredAt);put(out,"expiresAt",expiresAt);
        put(out,"responseWindowSeconds",responseWindowSeconds(offeredAt,expiresAt));
        put(out,"serviceTypeId",serviceTypeId);put(out,"optionId",optionId);put(out,"marketId",marketId);
        return out;
    }
    private static void put(Map<String,String> out,String key,Object value){if(value!=null)out.put(key,value.toString());}
}

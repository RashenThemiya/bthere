package com.jobhub.service.customer;

import com.jobhub.repository.job.BookingOfferRepository;
import com.jobhub.repository.job.RatingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Ring order for providers who all qualify equally (they travel to the customer inside an area they declared).
 * Providers never offered a booking come first, earliest registered (lowest id) first, so new providers get the
 * bookings they need to earn ratings. Everyone else is ordered by waiting time since their latest offer multiplied by
 * a rating boost: well-rated providers move up the queue faster, but anyone who waits long enough is rung.
 */
@Component
@RequiredArgsConstructor
public class ProviderRotation {
    /** Ratings are blended with this many imaginary ratings of PRIOR_RATING, so a single rating cannot dominate. */
    static final int PRIOR_COUNT = 5;
    static final double PRIOR_RATING = 4.0;

    private final BookingOfferRepository offers;
    private final RatingRepository ratings;

    /** Returns providerIds in ring order. */
    public List<Long> order(Long optionId, List<Long> providerIds, Instant now) {
        if (providerIds.isEmpty()) return List.of();
        Map<Long, Instant> lastOffer = new HashMap<>();
        for (Object[] row : offers.latestOfferExpiries(providerIds)) {
            if (row[1] instanceof Instant at) lastOffer.put((Long) row[0], at);
        }
        Map<Long, Double> rating = new HashMap<>();
        for (Object[] row : ratings.optionSummaries(optionId, providerIds)) {
            rating.put((Long) row[0], smoothed(((Number) row[1]).doubleValue(), ((Number) row[2]).longValue()));
        }
        List<Long> fresh = new ArrayList<>(), waiting = new ArrayList<>();
        for (Long id : providerIds) (lastOffer.containsKey(id) ? waiting : fresh).add(id);
        fresh.sort(Comparator.naturalOrder());
        Map<Long, Double> score = new HashMap<>();
        for (Long id : waiting) {
            // An offer still ringing elsewhere counts as just offered.
            long seconds = Math.max(1, Duration.between(lastOffer.get(id), now).toSeconds());
            score.put(id, seconds * boost(rating.getOrDefault(id, PRIOR_RATING)));
        }
        waiting.sort(Comparator.comparing((Long id) -> score.get(id)).reversed().thenComparing(Comparator.naturalOrder()));
        List<Long> ordered = new ArrayList<>(fresh);
        ordered.addAll(waiting);
        return ordered;
    }

    static double smoothed(double average, long count) {
        return (PRIOR_RATING * PRIOR_COUNT + average * count) / (PRIOR_COUNT + count);
    }

    static double boost(double rating) {
        if (rating >= 4.5) return 2.0;
        if (rating >= 4.0) return 1.5;
        if (rating >= 3.5) return 1.0;
        return 0.5;
    }
}

package com.jobhub.service.customer;

import com.jobhub.repository.job.BookingOfferRepository;
import com.jobhub.repository.job.RatingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProviderRotationTest {
    private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");
    private final BookingOfferRepository offers = mock(BookingOfferRepository.class);
    private final RatingRepository ratings = mock(RatingRepository.class);
    private final ProviderRotation rotation = new ProviderRotation(offers, ratings);
    private final List<Object[]> lastOffers = new ArrayList<>();
    private final List<Object[]> ratingRows = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(offers.latestOfferExpiries(any())).thenReturn(lastOffers);
        when(ratings.optionSummaries(eq(1L), any())).thenReturn(ratingRows);
    }

    private void lastOffer(long providerId, int minutesAgo) {
        lastOffers.add(new Object[]{providerId, NOW.minusSeconds(minutesAgo * 60L)});
    }

    private void rated(long providerId, double average, long count) {
        ratingRows.add(new Object[]{providerId, average, count});
    }

    @Test
    void neverOfferedProvidersComeFirstByRegistrationThenLongestWaitingWithoutRatings() {
        lastOffer(10, 5);
        lastOffer(11, 30);

        assertThat(rotation.order(1L, List.of(10L, 11L, 13L, 12L), NOW)).containsExactly(12L, 13L, 11L, 10L);
    }

    @Test
    void highRatingMovesAProviderUpButALongWaitStillWins() {
        lastOffer(1, 20); // well rated: 20 min x 2 = 40
        rated(1, 4.9, 40);
        lastOffer(2, 30); // average: 30 min x 1 = 30
        rated(2, 3.8, 40);
        assertThat(rotation.order(1L, List.of(2L, 1L), NOW)).containsExactly(1L, 2L);

        lastOffers.clear();
        lastOffer(1, 20);
        lastOffer(2, 45); // 45 > 40
        assertThat(rotation.order(1L, List.of(2L, 1L), NOW)).containsExactly(2L, 1L);
    }

    @Test
    void lowRatedProvidersStillGetTheirTurn() {
        lastOffer(1, 10);  // unrated counts as 4.0: 10 x 1.5 = 15
        lastOffer(2, 40);  // 2.5 from 30 ratings: 40 x 0.5 = 20
        rated(2, 2.5, 30);

        assertThat(rotation.order(1L, List.of(1L, 2L), NOW)).containsExactly(2L, 1L);
    }

    @Test
    void oneLuckyRatingDoesNotDominate() {
        assertThat(ProviderRotation.smoothed(5.0, 1)).isCloseTo(4.17, within(0.01));
        assertThat(ProviderRotation.smoothed(4.8, 20)).isCloseTo(4.64, within(0.01));
        assertThat(ProviderRotation.boost(4.17)).isEqualTo(1.5);
        assertThat(ProviderRotation.boost(4.64)).isEqualTo(2.0);
        assertThat(ProviderRotation.boost(3.5)).isEqualTo(1.0);
        assertThat(ProviderRotation.boost(3.49)).isEqualTo(0.5);
    }

    @Test
    void noCandidatesMeansNoQueries() {
        assertThat(rotation.order(1L, List.of(), NOW)).isEmpty();
    }
}

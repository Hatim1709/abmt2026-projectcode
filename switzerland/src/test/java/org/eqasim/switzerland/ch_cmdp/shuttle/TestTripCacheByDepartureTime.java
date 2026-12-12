package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.contribs.discrete_mode_choice.model.estimation.CachedTripEstimator;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.TripEstimator;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.candidates.DefaultTripCandidate;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.candidates.TripCandidate;
import org.matsim.core.population.PopulationUtils;
import org.matsim.utils.objectattributes.attributable.AttributesImpl;

/**
 * Decision 4 of 12 December: the DMC trip cache is keyed by trip and departure time (backport of DMC 2026w12, see
 * the CachedTripEstimator in core). The same trip at another departure time, as when an earlier trip of the tour
 * changes mode, must be estimated again instead of reusing the first estimate.
 */
public class TestTripCacheByDepartureTime {
	private static class CountingEstimator implements TripEstimator {
		final List<Double> departures = new ArrayList<>();

		@Override
		public TripCandidate estimateTrip(org.matsim.api.core.v01.population.Person person, String mode,
				DiscreteModeChoiceTrip trip, List<TripCandidate> preceedingTrips) {
			departures.add(trip.getDepartureTime());
			return new DefaultTripCandidate(-trip.getDepartureTime() / 3600.0, mode, 600.0);
		}
	}

	private static DiscreteModeChoiceTrip trip() {
		Activity home = PopulationUtils.createActivityFromCoordAndLinkId("home", new Coord(0, 0),
				Id.createLinkId("a"));
		Activity work = PopulationUtils.createActivityFromCoordAndLinkId("work", new Coord(1000, 0),
				Id.createLinkId("b"));
		return new DiscreteModeChoiceTrip(home, work, "pt", List.of(PopulationUtils.createLeg("pt")), 0, 0, 0,
				new AttributesImpl());
	}

	@Test
	public void testSameTripAtAnotherDepartureTimeIsEstimatedAgain() {
		CountingEstimator delegate = new CountingEstimator();
		CachedTripEstimator cache = new CachedTripEstimator(delegate, Set.of("pt"));
		DiscreteModeChoiceTrip trip = trip();

		trip.setDepartureTime(8 * 3600.0);
		TripCandidate first = cache.estimateTrip(null, "pt", trip, List.of());
		TripCandidate again = cache.estimateTrip(null, "pt", trip, List.of());

		trip.setDepartureTime(8 * 3600.0 + 900.0);
		TripCandidate later = cache.estimateTrip(null, "pt", trip, List.of());

		assertSame(first, again);
		assertNotSame(first, later);
		assertEquals(List.of(8 * 3600.0, 8 * 3600.0 + 900.0), delegate.departures);

		// back to the first departure time: from the cache
		trip.setDepartureTime(8 * 3600.0);
		assertSame(first, cache.estimateTrip(null, "pt", trip, List.of()));
		assertEquals(2, delegate.departures.size());
	}

	@Test
	public void testModesNotCachedAreAlwaysEstimated() {
		CountingEstimator delegate = new CountingEstimator();
		CachedTripEstimator cache = new CachedTripEstimator(delegate, Set.of("pt"));
		DiscreteModeChoiceTrip trip = trip();
		trip.setDepartureTime(8 * 3600.0);

		cache.estimateTrip(null, "car", trip, List.of());
		cache.estimateTrip(null, "car", trip, List.of());

		assertEquals(2, delegate.departures.size());
	}
}

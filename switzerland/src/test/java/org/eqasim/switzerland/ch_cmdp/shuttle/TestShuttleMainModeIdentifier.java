package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;

import java.util.List;
import java.util.Set;

import org.junit.Test;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.router.TripStructureUtils;

public class TestShuttleMainModeIdentifier {
	private final ShuttleMainModeIdentifier identifier = new ShuttleMainModeIdentifier(
			Set.of("shuttle", "shuttle_feeder"));

	private static Leg leg(String mode, String routingMode) {
		Leg leg = PopulationUtils.createLeg(mode);
		TripStructureUtils.setRoutingMode(leg, routingMode);
		return leg;
	}

	private String mainMode(PlanElement... elements) {
		return identifier.identifyMainMode(List.of(elements));
	}

	@Test
	public void testShuttleTrips() {
		assertEquals("shuttle", mainMode(leg("walk", "shuttle"), leg("shuttle", "shuttle"), leg("walk", "shuttle")));
		assertEquals("shuttle_feeder", mainMode(leg("walk", "shuttle_feeder"), leg("shuttle", "shuttle_feeder"),
				leg("walk", "shuttle_feeder"), leg("pt", "shuttle_feeder"), leg("walk", "shuttle_feeder")));
	}

	@Test
	public void testOtherTripsAsMatsimDefault() {
		assertEquals("car", mainMode(leg("walk", "car"), leg("car", "car"), leg("walk", "car")));
		assertEquals("pt", mainMode(leg("walk", "pt"), leg("pt", "pt"), leg("walk", "pt")));
		// a public transport trip without a vehicle stays "walk", as in the reference run
		assertEquals("walk", mainMode(leg("walk", "pt")));
	}
}

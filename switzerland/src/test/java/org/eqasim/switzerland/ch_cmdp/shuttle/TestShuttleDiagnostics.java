package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.contrib.drt.optimizer.constraints.DrtRouteConstraints;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.core.population.PopulationUtils;

/** Invalid utilities of shuttle options are replaced, counted and described without personal details. */
public class TestShuttleDiagnostics {
	private final ShuttleDiagnostics diagnostics = new ShuttleDiagnostics();

	@Test
	public void testValidUtilityUnchanged() {
		assertEquals(-3.5, diagnostics.check(ShuttleDiagnostics.SHUTTLE, -3.5, () -> "unused"), 0.0);
		assertEquals(0, diagnostics.getIterationCount(ShuttleDiagnostics.SHUTTLE));
	}

	@Test
	public void testInvalidUtilityReplacedAndCounted() {
		for (double invalid : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY }) {
			assertEquals(ShuttleDiagnostics.INVALID_UTILITY,
					diagnostics.check(ShuttleDiagnostics.SHUTTLE, invalid, () -> "details"), 0.0);
		}
		assertEquals(3, diagnostics.getIterationCount(ShuttleDiagnostics.SHUTTLE));
		assertEquals(0, diagnostics.getIterationCount(ShuttleDiagnostics.FEEDER));

		// details that fail to build do not stop the run
		assertEquals(ShuttleDiagnostics.INVALID_UTILITY, diagnostics.check(ShuttleDiagnostics.FEEDER, Double.NaN, () -> {
			throw new IllegalStateException("test");
		}), 0.0);
		assertEquals(1, diagnostics.getIterationCount(ShuttleDiagnostics.FEEDER));
	}

	@Test
	public void testIsInvalid() {
		assertTrue(ShuttleDiagnostics.isInvalid(ShuttleDiagnostics.INVALID_UTILITY));
		// a feeder trip whose shuttle part was invalid: train utility plus the marker
		assertTrue(ShuttleDiagnostics.isInvalid(-12.0 + ShuttleDiagnostics.INVALID_UTILITY));
		assertTrue(ShuttleDiagnostics.isInvalid(Double.NaN));
		assertTrue(ShuttleDiagnostics.isInvalid(Double.NEGATIVE_INFINITY));
		assertFalse(ShuttleDiagnostics.isInvalid(-50.0));
		assertFalse(ShuttleDiagnostics.isInvalid(2.0));
	}

	@Test
	public void testDescribeLegs() {
		Leg walk = PopulationUtils.createLeg("walk");
		walk.setTravelTime(120.0);

		DrtRoute route = new DrtRoute(Id.createLinkId("a"), Id.createLinkId("b"));
		route.setDirectRideTime(300.0);
		// requested at 0: board by 900 s at the latest, arrive by 1050 s (1.5 x 300 s + 600 s)
		route.setConstraints(new DrtRouteConstraints(0.0, 900.0, 1050.0, Double.POSITIVE_INFINITY, 0.0, 0.0, true));
		Leg shuttle = PopulationUtils.createLeg("shuttle");
		shuttle.setRoute(route);
		shuttle.setTravelTime(1050.0);

		Leg withoutTime = PopulationUtils.createLeg("walk");

		assertEquals("walk 120 s > shuttle 1050 s (direct 300 s, max travel 1050 s, max wait 900 s) | walk (no time)",
				ShuttleDiagnostics.describeLegs(List.of(walk, shuttle,
						PopulationUtils.createActivityFromCoord("shuttle_feeder interaction", new Coord(0, 0)),
						withoutTime)));
	}

	@Test
	public void testDescribeValueHidesTheValue() {
		assertEquals("missing", ShuttleDiagnostics.describeValue(null));
		assertEquals("valid", ShuttleDiagnostics.describeValue(4321.0));
		assertEquals("invalid (NaN)", ShuttleDiagnostics.describeValue(Double.NaN));
	}
}

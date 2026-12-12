package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.utils.objectattributes.attributable.AttributesImpl;

/**
 * Two services in one run (decision 1): every component finds the service of a trip by its modes and applies that
 * service's stops and rules. Entre-deux-Lacs around x = 0 with the hub rule, Le Locle around x = 50 km without.
 */
public class TestShuttleServices {
	private static ShuttleServiceConfigGroup config(String name, boolean hubRule) {
		ShuttleServiceConfigGroup config = new ShuttleServiceConfigGroup();
		config.name = name;
		config.mode = "shuttle_" + name;
		config.feederMode = "shuttle_" + name + "_feeder";
		config.useHubRule = hubRule;
		return config;
	}

	private static ShuttleStops stops(double x, double walk_m) {
		TransitSchedule schedule = ScenarioUtils.createScenario(ConfigUtils.createConfig()).getTransitSchedule();
		TransitStopFacility stop = schedule.getFactory().createTransitStopFacility(
				Id.create("s" + x, TransitStopFacility.class), new Coord(x, 0), false);
		stop.setLinkId(Id.createLinkId("link" + x));
		return new ShuttleStops(List.of(stop), walk_m);
	}

	static ShuttleServices twoServices() {
		return new ShuttleServices(List.of( //
				new ShuttleServices.Service(config("edl", true), stops(0, 550)), //
				new ShuttleServices.Service(config("lelocle", false), stops(50000, 500))));
	}

	private static DiscreteModeChoiceTrip trip(double originX, double destinationX) {
		Activity origin = PopulationUtils.createActivityFromCoord("home", new Coord(originX, 0));
		Activity destination = PopulationUtils.createActivityFromCoord("work", new Coord(destinationX, 0));
		return new DiscreteModeChoiceTrip(origin, destination, "pt", List.of(), 0, 0, 0, new AttributesImpl());
	}

	@Test
	public void testLookups() {
		ShuttleServices services = twoServices();
		assertEquals("lelocle", services.byDrtMode("shuttle_lelocle").config().name);
		assertEquals("edl", services.byFeederMode("shuttle_edl_feeder").config().name);
		assertNull(services.byDrtMode("shuttle_edl_feeder"));
		assertTrue(services.isFeederMode("shuttle_lelocle_feeder"));
		assertFalse(services.isDrtMode("pt"));
		assertEquals(Set.of("shuttle_edl", "shuttle_lelocle", "shuttle_edl_feeder", "shuttle_lelocle_feeder"),
				services.allModes());
	}

	@Test
	public void testServiceOfElements() {
		ShuttleServices services = twoServices();

		Leg ride = PopulationUtils.createLeg("shuttle_lelocle");
		Leg walk = PopulationUtils.createLeg("walk");
		TripStructureUtils.setRoutingMode(walk, "shuttle_edl");
		assertSame(services.byDrtMode("shuttle_lelocle"), services.ofElements(List.of(ride)));
		// a shuttle trip that the router made a walk: found by its routing mode
		assertSame(services.byDrtMode("shuttle_edl"), services.ofElements(List.<PlanElement>of(walk)));
	}

	@Test
	public void testConstraintUsesTheServicesOwnStops() {
		ShuttleConstraint constraint = new ShuttleConstraint(twoServices());

		// both ends near Entre-deux-Lacs stops: shuttle_edl yes, shuttle_lelocle no
		assertTrue(constraint.validateBeforeEstimation(trip(100, 400), "shuttle_edl", List.of()));
		assertFalse(constraint.validateBeforeEstimation(trip(100, 400), "shuttle_lelocle", List.of()));

		// Le Locle walking distance is 500 m, Entre-deux-Lacs 550 m
		assertFalse(constraint.validateBeforeEstimation(trip(50520, 50000), "shuttle_lelocle", List.of()));
		assertTrue(constraint.validateBeforeEstimation(trip(520, 0), "shuttle_edl", List.of()));

		// feeder: one end near the service's stops is enough
		assertTrue(constraint.validateBeforeEstimation(trip(50100, 20000), "shuttle_lelocle_feeder", List.of()));
		assertFalse(constraint.validateBeforeEstimation(trip(50100, 20000), "shuttle_edl_feeder", List.of()));

		// other modes are not this constraint's business
		assertTrue(constraint.validateBeforeEstimation(trip(100, 400), "pt", List.of()));
	}
}

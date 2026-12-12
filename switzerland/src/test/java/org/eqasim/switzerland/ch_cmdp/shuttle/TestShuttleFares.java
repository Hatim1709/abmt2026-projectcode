package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.predictors.SwissPtRoutePredictor;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.variables.SwissPtLegVariables;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.variables.SwissPtVariables;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.Authority;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.NetworkOfDistances;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.ZonalRegistry;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.Zone;
import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.pt.routes.TransitPassengerRoute;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

/**
 * Zone-exact fares (decision 6): a shuttle ride is priced like a public transport ride between its stops, with the
 * zones of the road it drives through.
 *
 * <p>The test world: a straight road from x = 0 to 4000 m with nodes every 1000 m. Public stops A (zone 10), M
 * (zone 11, at the middle of the road) and B (zone 12, at the end), all of one fare network "ov". A and B are also
 * in SBB's distance tariff (priority 0), M is not, as for many bus stops: SBB never prices a ride both ends share
 * a fare network for, so M still counts. The shuttle stops are A itself (same ID) at the start and a new stop
 * "S2" next to B (no zones of its own).
 */
public class TestShuttleFares {
	private static final String MODE = "shuttle_test";

	private final Authority ov = new Authority("ov", 1, "zonal");
	private final Authority sbb = new Authority("SBB", 0, "DistanceBased");

	private static Network network() {
		Network network = NetworkUtils.createNetwork();
		Node[] nodes = new Node[5];
		for (int i = 0; i < 5; i++) {
			nodes[i] = NetworkUtils.createAndAddNode(network, Id.createNodeId("n" + i), new Coord(1000 * i, 0));
		}
		for (int i = 0; i < 4; i++) {
			for (boolean forward : new boolean[] { true, false }) {
				Node from = forward ? nodes[i] : nodes[i + 1];
				Node to = forward ? nodes[i + 1] : nodes[i];
				Link link = NetworkUtils.createAndAddLink(network,
						Id.createLinkId("l" + from.getId().toString().substring(1) + to.getId().toString().substring(1)),
						from, to, 1000.0, 10.0, 1000.0, 1.0);
				link.setAllowedModes(Set.of("car"));
			}
		}
		return network;
	}

	private static TransitStopFacility stop(TransitSchedule schedule, String id, double x, double y, String link) {
		TransitStopFacility stop = schedule.getFactory().createTransitStopFacility(
				Id.create(id, TransitStopFacility.class), new Coord(x, y), false);
		stop.setLinkId(Id.createLinkId(link));
		stop.setName(id);
		return stop;
	}

	private ZonalRegistry zones() {
		return new ZonalRegistry(List.of(ov, sbb), List.of(new Zone(ov, "10", List.of("A")),
				new Zone(ov, "11", List.of("M")), new Zone(ov, "12", List.of("B")),
				new Zone(sbb, "SBB", List.of("A", "B"))));
	}

	private ShuttleFares fares(boolean zoneFares) {
		TransitSchedule schedule = ScenarioUtils.createScenario(ConfigUtils.createConfig()).getTransitSchedule();
		schedule.addStopFacility(stop(schedule, "A", 0, 0, "l01"));
		schedule.addStopFacility(stop(schedule, "M", 2000, 100, "l12"));
		schedule.addStopFacility(stop(schedule, "B", 4000, 0, "l34"));

		ShuttleServiceConfigGroup config = new ShuttleServiceConfigGroup();
		config.name = "test";
		config.mode = MODE;
		config.feederMode = "";
		config.zoneFares = zoneFares;

		ShuttleStops stops = new ShuttleStops(List.of(stop(schedule, "A", 0, 0, "l01"),
				stop(schedule, "S2", 4000, 50, "l34")), 500.0);

		ShuttleServices services = new ShuttleServices(List.of(new ShuttleServices.Service(config, stops)));
		return new ShuttleFares(services, network(), schedule, zones(), new NetworkOfDistances());
	}

	private static List<String> stopIds(TransitRoute route) {
		return route.getStops().stream().map(s -> s.getStopFacility().getId().toString()).collect(Collectors.toList());
	}

	@Test
	public void testZonesPassedThroughAreAdded() {
		ShuttleFares fares = fares(true);
		// A (same ID), M for zone 11 on the way, B standing in for the new stop S2
		assertEquals(List.of("A", "M", "B"),
				stopIds(fares.pricingRoute(MODE, Id.createLinkId("l01"), Id.createLinkId("l34"))));
		assertEquals(List.of("B", "M", "A"),
				stopIds(fares.pricingRoute(MODE, Id.createLinkId("l34"), Id.createLinkId("l01"))));
	}

	@Test
	public void testPricingAuthorities() {
		ShuttleFares fares = fares(true);
		TransitSchedule schedule = fares.pricingSchedule();
		TransitStopFacility a = schedule.getFacilities().get(Id.create("A", TransitStopFacility.class));
		TransitStopFacility b = schedule.getFacilities().get(Id.create("B", TransitStopFacility.class));
		TransitStopFacility m = schedule.getFacilities().get(Id.create("M", TransitStopFacility.class));
		assertEquals(Set.of("ov"), fares.pricingAuthorities(a, b)); // ov (1) before SBB (0)
		assertEquals(Set.of("ov"), fares.pricingAuthorities(a, m));
	}

	@Test
	public void testFlatFareServiceHasNoPricingRoutes() {
		ShuttleFares fares = fares(false);
		assertNull(fares.pricingRoute(MODE, Id.createLinkId("l01"), Id.createLinkId("l34")));
		assertFalse(fares.isZoneExact(MODE));
	}

	private static Leg walk(double departure_s) {
		Leg leg = PopulationUtils.createLeg("walk");
		leg.setDepartureTime(departure_s);
		leg.setTravelTime(60.0);
		return leg;
	}

	private static List<PlanElement> shuttleTrip() {
		DrtRoute route = new DrtRoute(Id.createLinkId("l01"), Id.createLinkId("l34"));
		route.setDistance(4000.0);
		Leg shuttle = PopulationUtils.createLeg(MODE);
		shuttle.setRoute(route);
		shuttle.setDepartureTime(60.0);
		shuttle.setTravelTime(600.0);
		return List.of(walk(0.0), shuttle, walk(660.0));
	}

	@Test
	public void testShuttleLegPricedAsPublicTransportLeg() {
		ShuttleFares fares = fares(true);
		List<PlanElement> original = shuttleTrip();
		List<PlanElement> priced = fares.forPricing(original);

		assertEquals(3, priced.size());
		assertSame(original.get(0), priced.get(0));
		assertSame(original.get(2), priced.get(2));

		Leg pt = (Leg) priced.get(1);
		assertEquals("pt", pt.getMode());
		TransitPassengerRoute route = (TransitPassengerRoute) pt.getRoute();
		assertEquals("A", route.getAccessStopId().toString());
		assertEquals("B", route.getEgressStopId().toString());
		assertEquals(4000.0, route.getDistance(), 0.0);
		assertEquals(MODE, ((Leg) original.get(1)).getMode()); // the plan itself is not changed
	}

	/** The Swiss fare calculator's route predictor sees all three zones, as for a bus along the same road. */
	@Test
	public void testFarePredictorSeesZonesPassedThrough() {
		ShuttleFares fares = fares(true);
		SwissPtVariables variables = new SwissPtRoutePredictor(fares.pricingSchedule(), zones(),
				new NetworkOfDistances()).predictPtVariables(fares.forPricing(shuttleTrip()));

		assertEquals(1, variables.legVariables.size());
		SwissPtLegVariables leg = variables.legVariables.get(0);
		assertTrue(leg.getZones().containsKey("ov"));
		assertEquals(Set.of("10", "11", "12"),
				leg.getZones().get("ov").stream().map(Zone::getZoneId).collect(Collectors.toSet()));
	}

	@Test
	public void testZonesOfStopWithLinkSuffix() {
		ShuttleFares fares = fares(true);
		TransitSchedule schedule = ScenarioUtils.createScenario(ConfigUtils.createConfig()).getTransitSchedule();
		TransitStopFacility platform = stop(schedule, "A.link:pt_A", 0, 0, "l01");
		assertEquals(Set.of("10", "SBB"),
				fares.zonesOf(platform).stream().map(Zone::getZoneId).collect(Collectors.toSet()));
	}
}

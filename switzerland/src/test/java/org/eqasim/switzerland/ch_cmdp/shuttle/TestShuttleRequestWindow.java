package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

import java.util.Optional;

import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Route;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSetImpl;
import org.matsim.contrib.drt.optimizer.constraints.DrtRouteConstraints;
import org.matsim.contrib.drt.routing.DefaultDrtRouteConstraintsCalculator;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.dvrp.load.IntegerLoadType;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.routes.GenericRouteImpl;

/**
 * 13 December: the request's time window counts from the actual request, not from the planned departure (decision 5,
 * "after booking"). DRT 2025w33 computes absolute times when the leg is routed; a traveller who arrives late at the
 * shuttle found a closed window and was rejected by any fleet.
 */
public class TestShuttleRequestWindow {
	private static final double MAX_WAIT = 900.0;
	private static final double ALPHA = 1.5;
	private static final double BETA = 600.0;
	private static final double DIRECT_RIDE = 300.0;
	private static final IntegerLoadType LOAD_TYPE = new IntegerLoadType("passengers");

	private static Link[] links() {
		Network network = NetworkUtils.createNetwork();
		Node a = NetworkUtils.createAndAddNode(network, Id.createNodeId("a"), new Coord(0, 0));
		Node b = NetworkUtils.createAndAddNode(network, Id.createNodeId("b"), new Coord(2000, 0));
		Link ab = NetworkUtils.createAndAddLink(network, Id.createLinkId("ab"), a, b, 2000, 10, 1000, 1);
		Link ba = NetworkUtils.createAndAddLink(network, Id.createLinkId("ba"), b, a, 2000, 10, 1000, 1);
		return new Link[] { ab, ba };
	}

	/** A route as DRT's own routing builds it for a planned departure. */
	private static DrtRoute plannedRoute(double plannedDeparture) {
		DrtConfigGroup drt = new DrtConfigGroup();
		DrtOptimizationConstraintsSetImpl set = drt.addOrGetDrtOptimizationConstraintsParams()
				.addOrGetDefaultDrtOptimizationConstraintsSet();
		set.setMaxWaitTime(MAX_WAIT);
		set.setMaxTravelTimeAlpha(ALPHA);
		set.setMaxTravelTimeBeta(BETA);
		DefaultDrtRouteConstraintsCalculator calculator = new DefaultDrtRouteConstraintsCalculator(drt,
				(time, from, to, person, attributes) -> Optional.empty());
		Link[] l = links();
		DrtRoute route = new DrtRoute(l[0].getId(), l[1].getId());
		route.setDirectRideTime(DIRECT_RIDE);
		route.setDistance(2000);
		route.setLoad(LOAD_TYPE.fromInt(2), LOAD_TYPE);
		route.setConstraints(
				calculator.calculateRouteConstraints(plannedDeparture, l[0], l[1], null, null, DIRECT_RIDE, 2000));
		return route;
	}

	@Test
	public void drtComputesAbsoluteTimesAtThePlannedDeparture() {
		DrtRouteConstraints c = plannedRoute(8 * 3600.0).getConstraints();
		assertEquals("the planned departure", 8 * 3600.0, c.earliestStartTime(), 1e-9);
		assertEquals(8 * 3600.0 + MAX_WAIT, c.latestStartTime(), 1e-9);
	}

	@Test
	public void lateTravellerGetsTheFullWindowFromTheRequest() {
		double planned = 14 * 3600.0;
		DrtRoute route = plannedRoute(planned);
		DrtRouteConstraints before = route.getConstraints();
		double now = planned + 9553.0; // 2.65 h late, as one of the rejections of 12 December

		DrtRoute shifted = (DrtRoute) ShuttlePassengerEngine.windowFromRequest(route, now, LOAD_TYPE);

		assertNotSame(route, shifted);
		DrtRouteConstraints c = shifted.getConstraints();
		assertEquals(now, c.earliestStartTime(), 1e-9);
		assertEquals("maximum wait from the request", MAX_WAIT, c.latestStartTime() - now, 1e-9);
		assertEquals("latest arrival from the request", before.latestArrivalTime() - planned,
				c.latestArrivalTime() - now, 1e-9);
		assertEquals(before.maxRideDuration(), c.maxRideDuration(), 0.0);
		assertEquals(before.allowRejection(), c.allowRejection());
		// the plan's own route is unchanged (DrtRoute.clone() would share its description and change it too)
		assertEquals(before, route.getConstraints());
		assertEquals(planned + MAX_WAIT, route.getConstraints().latestStartTime(), 1e-9);
		assertEquals(DIRECT_RIDE, shifted.getDirectRideTime(), 0.0);
		assertEquals(route.getDistance(), shifted.getDistance(), 0.0);
		assertEquals(route.getStartLinkId(), shifted.getStartLinkId());
		assertEquals(route.getEndLinkId(), shifted.getEndLinkId());
		assertEquals("two travellers in one request", LOAD_TYPE.fromInt(2), shifted.getLoad(LOAD_TYPE));
	}

	@Test
	public void earlyTravellerDoesNotGetALongerWindow() {
		double planned = 9 * 3600.0;
		double now = planned - 780.0; // 13 min early, as the 771 s wait in Le Locle
		DrtRouteConstraints c = ((DrtRoute) ShuttlePassengerEngine.windowFromRequest(plannedRoute(planned), now, LOAD_TYPE))
				.getConstraints();
		assertEquals(MAX_WAIT, c.latestStartTime() - now, 1e-9);
	}

	@Test
	public void onTimeAndOtherRoutesAreLeftAsTheyAre() {
		DrtRoute route = plannedRoute(10 * 3600.0);
		assertSame(route, ShuttlePassengerEngine.windowFromRequest(route, 10 * 3600.0, LOAD_TYPE));

		Route generic = new GenericRouteImpl(Id.createLinkId("ab"), Id.createLinkId("ba"));
		assertSame(generic, ShuttlePassengerEngine.windowFromRequest(generic, 10 * 3600.0, LOAD_TYPE));

		DrtRoute withoutConstraints = new DrtRoute(Id.createLinkId("ab"), Id.createLinkId("ba"));
		assertSame(withoutConstraints, ShuttlePassengerEngine.windowFromRequest(withoutConstraints, 10 * 3600.0, LOAD_TYPE));
	}
}

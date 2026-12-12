package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.Event;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEvent;
import org.matsim.contrib.drt.sharingmetrics.SharingMetricsTracker;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;

/**
 * Pooled share per shuttle (12 December): DRT's sharing tracker counts the events of every DRT mode, so with two
 * shuttles both drt_sharing_metrics files held the rides of both. ShuttleSharingMetricsTracker counts only its own
 * mode. Every tracker receives all events, as from the events manager.
 */
public class TestShuttleSharingMetricsTracker {
	private static final String EDL = "shuttle_edl";
	private static final String LL = "shuttle_lelocle";

	private static Id<Request> request(String id) {
		return Id.create(id, Request.class);
	}

	private static Id<DvrpVehicle> vehicle(String id) {
		return Id.create(id, DvrpVehicle.class);
	}

	private static DrtRequestSubmittedEvent submitted(double time, String mode, String request, String person) {
		return new DrtRequestSubmittedEvent(time, mode, request(request), List.of(Id.createPersonId(person)),
				Id.createLinkId("from"), Id.createLinkId("to"), 300.0, 2000.0, time, time + 600.0, time + 1800.0,
				1500.0, null, null);
	}

	/**
	 * Entre-deux-Lacs pools e1 and e2 in shuttle_1. Le Locle carries l1 alone, in a vehicle with the same id and at
	 * an overlapping time: the worst case for a tracker that mixes modes.
	 */
	private static List<Event> events() {
		return List.of( //
				submitted(50.0, EDL, "e1", "p1"), //
				submitted(60.0, LL, "l1", "p3"), //
				submitted(70.0, EDL, "e2", "p2"), //
				new PassengerPickedUpEvent(100.0, EDL, request("e1"), Id.createPersonId("p1"), vehicle("shuttle_1")), //
				new PassengerPickedUpEvent(150.0, LL, request("l1"), Id.createPersonId("p3"), vehicle("shuttle_1")), //
				new PassengerPickedUpEvent(200.0, EDL, request("e2"), Id.createPersonId("p2"), vehicle("shuttle_1")), //
				new PassengerDroppedOffEvent(250.0, LL, request("l1"), Id.createPersonId("p3"), vehicle("shuttle_1")), //
				new PassengerDroppedOffEvent(300.0, EDL, request("e1"), Id.createPersonId("p1"), vehicle("shuttle_1")), //
				new PassengerDroppedOffEvent(400.0, EDL, request("e2"), Id.createPersonId("p2"), vehicle("shuttle_1")));
	}

	private static void feed(SharingMetricsTracker tracker) {
		for (Event event : events()) {
			if (event instanceof DrtRequestSubmittedEvent submitted) {
				tracker.handleEvent(submitted);
			} else if (event instanceof PassengerPickedUpEvent pickedUp) {
				tracker.handleEvent(pickedUp);
			} else if (event instanceof PassengerDroppedOffEvent droppedOff) {
				tracker.handleEvent(droppedOff);
			}
		}
	}

	@Test
	public void eachShuttleCountsOnlyItsOwnRides() {
		SharingMetricsTracker edl = new ShuttleSharingMetricsTracker(EDL);
		SharingMetricsTracker ll = new ShuttleSharingMetricsTracker(LL);
		feed(edl);
		feed(ll);

		assertEquals(Set.of(request("e1"), request("e2")), edl.getPoolingRates().keySet());
		assertTrue(edl.getPoolingRates().get(request("e1")));
		assertTrue(edl.getPoolingRates().get(request("e2")));

		assertEquals(Set.of(request("l1")), ll.getPoolingRates().keySet());
		assertFalse("Le Locle's ride was alone in its vehicle", ll.getPoolingRates().get(request("l1")));
		assertEquals(Set.of(request("l1")), ll.getSharingFactors().keySet());
	}

	/** What happened before: DRT's own tracker counts every mode's rides, and here even pools across modes. */
	@Test
	public void drtTrackerMixesModes() {
		SharingMetricsTracker plain = new SharingMetricsTracker();
		feed(plain);
		assertEquals(3, plain.getPoolingRates().size());
		assertTrue(plain.getPoolingRates().get(request("l1")));
	}

	@Test
	public void resetClearsEachIteration() {
		SharingMetricsTracker edl = new ShuttleSharingMetricsTracker(EDL);
		feed(edl);
		edl.reset(1);
		assertTrue(edl.getPoolingRates().isEmpty());
		feed(edl);
		assertEquals(2, edl.getPoolingRates().size());
	}
}

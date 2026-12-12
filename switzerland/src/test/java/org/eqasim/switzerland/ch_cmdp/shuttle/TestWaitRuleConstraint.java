package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.candidates.DefaultRoutedTripCandidate;
import org.matsim.core.population.PopulationUtils;
import org.matsim.pt.routes.DefaultTransitPassengerRoute;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.utils.objectattributes.attributable.AttributesImpl;

/** The waiting rule (decision 3): first wait and transfer waits of at most 60 minutes. */
public class TestWaitRuleConstraint {
	private static final double LIMIT_S = 3600.0;

	/** A public transport leg that starts at the given time and boards after the given wait. */
	private static Leg pt(double departure_s, double wait_s) {
		DefaultTransitPassengerRoute route = new DefaultTransitPassengerRoute(Id.createLinkId("a"),
				Id.createLinkId("b"), Id.create("s1", TransitStopFacility.class),
				Id.create("s2", TransitStopFacility.class), Id.create("l", TransitLine.class),
				Id.create("r", TransitRoute.class));
		route.setBoardingTime(departure_s + wait_s);
		Leg leg = PopulationUtils.createLeg("pt");
		leg.setRoute(route);
		leg.setDepartureTime(departure_s);
		leg.setTravelTime(wait_s + 600.0);
		return leg;
	}

	private static Leg walk() {
		Leg leg = PopulationUtils.createLeg("walk");
		leg.setDepartureTime(0.0);
		leg.setTravelTime(120.0);
		return leg;
	}

	private static Leg shuttle() {
		Leg leg = PopulationUtils.createLeg("shuttle_edl");
		leg.setRoute(new DrtRoute(Id.createLinkId("c"), Id.createLinkId("d")));
		leg.setDepartureTime(0.0);
		leg.setTravelTime(900.0);
		return leg;
	}

	private static boolean allowed(List<? extends PlanElement> elements, double transferLimit_s) {
		return WaitRuleConstraint.isAllowed(elements, LIMIT_S, transferLimit_s);
	}

	@Test
	public void testFirstWait() {
		assertTrue(allowed(List.of(walk(), pt(0, 3600.0), walk()), LIMIT_S));
		assertFalse(allowed(List.of(walk(), pt(0, 3601.0), walk()), LIMIT_S));
	}

	@Test
	public void testTransferWait() {
		List<Leg> twoTrains = List.of(walk(), pt(0, 300.0), walk(), pt(1000, 4000.0), walk());
		assertFalse(allowed(twoTrains, LIMIT_S));
		assertTrue(allowed(twoTrains, 0.0)); // transfers not checked
	}

	/** After a shuttle ride, the wait for the train is a transfer; the shuttle's own wait is bounded by its promise. */
	@Test
	public void testShuttleThenTrain() {
		List<Leg> feeder = List.of(walk(), shuttle(), walk(), pt(1000, 4000.0), walk());
		assertFalse(allowed(feeder, LIMIT_S));
		assertTrue(allowed(feeder, 0.0));
		assertTrue(allowed(List.of(walk(), shuttle(), walk()), LIMIT_S));
	}

	/** Trips from or to outside the area keep their mode and are not checked. */
	@Test
	public void testOutsideNotChecked() {
		List<PlanElement> elements = List.of(walk(), pt(0, 5000.0), walk());
		WaitRuleConstraint constraint = new WaitRuleConstraint(LIMIT_S, LIMIT_S);

		for (String type : List.of("outside", "work")) {
			Activity origin = PopulationUtils.createActivityFromCoord(type, new Coord(0, 0));
			Activity destination = PopulationUtils.createActivityFromCoord("home", new Coord(5000, 0));
			DiscreteModeChoiceTrip trip = new DiscreteModeChoiceTrip(origin, destination, "pt", elements, 0, 0, 0,
					new AttributesImpl());
			boolean valid = constraint.validateAfterEstimation(trip,
					new DefaultRoutedTripCandidate(-1.0, "pt", elements, 600.0), List.of());
			if (type.equals("outside")) {
				assertTrue(valid);
			} else {
				assertFalse(valid);
			}
		}
	}
}

package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import java.util.List;
import java.util.Map;

import org.eqasim.core.simulation.mode_choice.utilities.UtilityEstimator;
import org.eqasim.core.simulation.mode_choice.utilities.predictors.PtPredictor;
import org.eqasim.core.simulation.modes.feeder_drt.router.FeederDrtRoutingModule;
import org.eqasim.core.simulation.modes.feeder_drt.router.FeederDrtRoutingModule.FeederDrtTripSegmentType;
import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.utils.objectattributes.attributable.AttributesImpl;

/**
 * Feeder (shuttle + train) utility: unchanged when valid, replaced when the train part or the shuttle part is
 * invalid. The parts are simplified to single walking legs; the estimators of the parts are stand-ins.
 */
public class TestShuttleFeederUtilityEstimator {
	private static final String FEEDER = "shuttle_feeder";

	private final ShuttleDiagnostics diagnostics = new ShuttleDiagnostics();

	private static Leg leg(FeederDrtTripSegmentType type, double travelTime_s) {
		Leg leg = PopulationUtils.createLeg("walk");
		TripStructureUtils.setRoutingMode(leg, FEEDER);
		leg.getAttributes().putAttribute(FeederDrtRoutingModule.CURRENT_SEGMENT_TYPE_ATTR, type);
		leg.setTravelTime(travelTime_s);
		return leg;
	}

	/** Shuttle part, change to the train, train part starting with a walk of the given duration. */
	private static List<PlanElement> elements(double trainWalk_s) {
		Activity change = PopulationUtils.createActivityFromCoord(FEEDER + " interaction", new Coord(1000, 0));
		change.setMaximumDuration(0);
		return List.of(leg(FeederDrtTripSegmentType.DRT, 300.0), change,
				leg(FeederDrtTripSegmentType.MAIN, trainWalk_s));
	}

	private static List<PlanElement> elements() {
		return elements(600.0);
	}

	private double estimate(double trainUtility, double shuttleUtility) {
		return estimate(elements(), (p, t, e) -> trainUtility, shuttleUtility);
	}

	private double estimate(List<PlanElement> elements, UtilityEstimator trainEstimator, double shuttleUtility) {
		Activity origin = PopulationUtils.createActivityFromCoord("home", new Coord(0, 0));
		Activity destination = PopulationUtils.createActivityFromCoord("work", new Coord(3000, 4000));
		DiscreteModeChoiceTrip trip = new DiscreteModeChoiceTrip(origin, destination, "pt", elements, 0, 0, 0,
				new AttributesImpl());
		Person person = PopulationUtils.getFactory().createPerson(Id.createPersonId("1"));

		ShuttleConfigGroup config = new ShuttleConfigGroup();
		ShuttleFeederUtilityEstimator estimator = new ShuttleFeederUtilityEstimator( //
				Map.of(FEEDER, trainEstimator), //
				Map.of(FEEDER, (p, t, e) -> shuttleUtility), //
				diagnostics, new PtPredictor((p, t, e) -> 0.0),
				new ShuttlePredictor(config, new ShuttleCostModel(config, null, null)));

		return estimator.estimateUtility(person, trip, elements);
	}

	@Test
	public void testValidUtilityUnchanged() {
		assertEquals(-3.0, estimate(-2.0, -1.0), 1e-12);
		assertEquals(0, diagnostics.getIterationCount(ShuttleDiagnostics.FEEDER));
	}

	@Test
	public void testInvalidTrainPart() {
		assertEquals(ShuttleDiagnostics.INVALID_UTILITY, estimate(Double.NaN, -1.0), 0.0);
		assertEquals(1, diagnostics.getIterationCount(ShuttleDiagnostics.FEEDER));
	}

	@Test
	public void testInvalidShuttlePart() {
		// the shuttle estimator has already replaced the invalid value and reported it
		assertEquals(ShuttleDiagnostics.INVALID_UTILITY, estimate(-2.0, ShuttleDiagnostics.INVALID_UTILITY), 0.0);
		assertEquals(0, diagnostics.getIterationCount(ShuttleDiagnostics.FEEDER));
	}

	/**
	 * The case found with the synthetic smoke test: the train part starts with a walk of -0.4 s (the rail router
	 * rounds the shuttle's arrival time to whole seconds). Valued like the Swiss public transport utility
	 * (walking time to the power 0.449), that walk made the whole option invalid; now it counts as 0 s.
	 */
	@Test
	public void testWalkJustBelowZeroCountsAsZero() {
		PtPredictor predictor = new PtPredictor((p, t, e) -> 0.0);
		UtilityEstimator swissLikeTrain = (p, t, e) -> -0.1
				* Math.pow(predictor.predict(p, t, e).accessEgressTime_min / 10.0, 0.449);

		assertEquals(-1.0 - 0.0, estimate(elements(-0.4), swissLikeTrain, -1.0), 1e-12);
		assertEquals(0, diagnostics.getIterationCount(ShuttleDiagnostics.FEEDER));
	}

	@Test
	public void testRoundingOnlyForSmallNegativeDurations() {
		List<PlanElement> elements = elements(-0.4);
		List<? extends PlanElement> rounded = ShuttleFeederUtilityEstimator.withoutRoundingErrors(elements);

		Leg original = (Leg) elements.get(2);
		Leg copy = (Leg) rounded.get(2);
		assertEquals(0.0, copy.getTravelTime().seconds(), 0.0);
		assertEquals(-0.4, original.getTravelTime().seconds(), 0.0); // the plan itself is not changed
		assertEquals(FEEDER, copy.getRoutingMode());
		assertEquals(FeederDrtTripSegmentType.MAIN,
				copy.getAttributes().getAttribute(FeederDrtRoutingModule.CURRENT_SEGMENT_TYPE_ATTR));

		// nothing to round: the same list; clearly negative durations are errors, left for the guard
		List<PlanElement> valid = elements(600.0);
		assertSame(valid, ShuttleFeederUtilityEstimator.withoutRoundingErrors(valid));
		List<PlanElement> wrong = elements(-5.0);
		assertSame(wrong, ShuttleFeederUtilityEstimator.withoutRoundingErrors(wrong));
	}

	@Test
	public void testSplitIntoParts() {
		List<List<PlanElement>> parts = ShuttleFeederUtilityEstimator.split(elements());
		assertEquals(2, parts.size());
		assertEquals(1, parts.get(0).size());
		assertEquals(1, parts.get(1).size());
	}
}

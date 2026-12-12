package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import java.util.List;
import java.util.Map;

import org.eqasim.core.simulation.mode_choice.utilities.UtilityEstimator;
import org.eqasim.core.simulation.mode_choice.utilities.predictors.PtPredictor;
import org.eqasim.core.simulation.modes.feeder_drt.router.FeederDrtRoutingModule;
import org.eqasim.core.simulation.modes.feeder_drt.router.FeederDrtRoutingModule.FeederDrtTripSegmentType;
import org.eqasim.switzerland.ch_cmdp.mode_choice.parameters.SwissCmdpModeParameters;
import org.junit.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.optimizer.constraints.DrtRouteConstraints;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.pt.routes.DefaultTransitPassengerRoute;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.utils.objectattributes.attributable.AttributesImpl;

/**
 * Feeder (shuttle + train) utility: unchanged when valid, replaced when the train part or the shuttle part is
 * invalid, plus the wait at the station after the shuttle and the change between shuttle and train. The parts are
 * mostly simplified to single walking legs (no shuttle ride, so neither term applies); the estimators of the parts
 * are stand-ins.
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
		return estimate(elements, trainEstimator, shuttleUtility, new ShuttleServiceConfigGroup());
	}

	/** One service with eqasim's default mode names; zone fares are tested in TestShuttleFares. */
	static ShuttleServices services(ShuttleServiceConfigGroup config) {
		return new ShuttleServices(List.of(new ShuttleServices.Service(config, null)));
	}

	private double estimate(List<PlanElement> elements, UtilityEstimator trainEstimator, double shuttleUtility,
			ShuttleServiceConfigGroup config) {
		ShuttleServices services = services(config);
		Activity origin = PopulationUtils.createActivityFromCoord("home", new Coord(0, 0));
		Activity destination = PopulationUtils.createActivityFromCoord("work", new Coord(3000, 4000));
		DiscreteModeChoiceTrip trip = new DiscreteModeChoiceTrip(origin, destination, "pt", elements, 0, 0, 0,
				new AttributesImpl());
		Person person = PopulationUtils.getFactory().createPerson(Id.createPersonId("1"));

		ShuttleFeederUtilityEstimator estimator = new ShuttleFeederUtilityEstimator( //
				Map.of(FEEDER, trainEstimator), //
				Map.of(FEEDER, (p, t, e) -> shuttleUtility), //
				diagnostics, new PtPredictor((p, t, e) -> 0.0),
				new ShuttlePredictor(services, new ShuttleCostModel(services, null, null, null, null)), services,
				parameters(), null, null, null, null);

		return estimator.estimateUtility(person, trip, elements);
	}

	private static final double LINE_SWITCH = -0.438;
	private static final double LINE_SWITCH_EXPONENT = 1.0394;

	/** Public transport waiting and line switches as calibrated: -0.02 per 10 minutes; -0.438 x switches^1.0394. */
	private static SwissCmdpModeParameters parameters() {
		SwissCmdpModeParameters parameters = SwissCmdpModeParameters.buildDefault();
		parameters.pt.betaWaitingTime_u_min = -0.02;
		parameters.pt.waitingTimeExponent = 1.0;
		parameters.pt.betaLineSwitch_u = LINE_SWITCH;
		parameters.pt.lineSwitchExponent = LINE_SWITCH_EXPONENT;
		parameters.timeScale_min = 10.0;
		return parameters;
	}

	private static ShuttleServiceConfigGroup config(boolean valueStationWait, boolean valueTransfer) {
		ShuttleServiceConfigGroup config = new ShuttleServiceConfigGroup();
		config.valueStationWait = valueStationWait;
		config.valueTransfer = valueTransfer;
		return config;
	}

	/**
	 * Shuttle ride with a direct ride of 600 s: maximum wait 900 s, maximum travel time 1.5 x 600 s + 600 s =
	 * 1500 s, planned as the leg's duration. With the delay share 0.5 the shuttle is expected to take 450 s of the
	 * 900 s slack (all of it as waiting), so it arrives 1500 - 600 - 450 = 450 s before the planned arrival.
	 */
	private static Leg shuttleLeg(double departure_s) {
		DrtRoute route = new DrtRoute(Id.createLinkId("a"), Id.createLinkId("b"));
		route.setDirectRideTime(600.0);
		route.setConstraints(new DrtRouteConstraints(departure_s, departure_s + 900.0, departure_s + 1500.0,
				Double.POSITIVE_INFINITY, 0.0, 0.0, true));
		Leg leg = PopulationUtils.createLeg("shuttle");
		TripStructureUtils.setRoutingMode(leg, FEEDER);
		leg.getAttributes().putAttribute(FeederDrtRoutingModule.CURRENT_SEGMENT_TYPE_ATTR,
				FeederDrtTripSegmentType.DRT);
		leg.setRoute(route);
		leg.setDepartureTime(departure_s);
		leg.setTravelTime(1500.0);
		return leg;
	}

	/** Train ride that boards 300 s after the leg starts (the routed wait) and rides 1500 s. */
	private static Leg trainLeg(double departure_s) {
		DefaultTransitPassengerRoute route = new DefaultTransitPassengerRoute(Id.createLinkId("c"),
				Id.createLinkId("d"), Id.create("s1", TransitStopFacility.class),
				Id.create("s2", TransitStopFacility.class), Id.create("l", TransitLine.class),
				Id.create("r", TransitRoute.class));
		route.setBoardingTime(departure_s + 300.0);
		Leg leg = PopulationUtils.createLeg("pt");
		TripStructureUtils.setRoutingMode(leg, FEEDER);
		leg.getAttributes().putAttribute(FeederDrtRoutingModule.CURRENT_SEGMENT_TYPE_ATTR,
				FeederDrtTripSegmentType.MAIN);
		leg.setRoute(route);
		leg.setDepartureTime(departure_s);
		leg.setTravelTime(1800.0);
		return leg;
	}

	private static Activity change() {
		Activity change = PopulationUtils.createActivityFromCoord(FEEDER + " interaction", new Coord(1000, 0));
		change.setMaximumDuration(0);
		return change;
	}

	/** Shuttle to the station, then the train; or (toStation false) the train, then the shuttle home. */
	private static List<PlanElement> withRoutes(boolean toStation) {
		return toStation ? List.of(shuttleLeg(0.0), change(), trainLeg(1500.0))
				: List.of(trainLeg(0.0), change(), shuttleLeg(1800.0));
	}

	@Test
	public void testStationWait() {
		List<PlanElement> elements = withRoutes(true);
		// routed wait 300 s + 450 s by which the shuttle arrives earlier than planned
		assertEquals(750.0, ShuttleFeederUtilityEstimator.stationWait_s(List.of(elements.get(0)),
				List.of(elements.get(2)), 0.5), 1e-9);
		// a later expected arrival (delay share 1: the whole slack) leaves only the routed wait
		assertEquals(300.0, ShuttleFeederUtilityEstimator.stationWait_s(List.of(elements.get(0)),
				List.of(elements.get(2)), 1.0), 1e-9);
	}

	@Test
	public void testStationWaitUtility() {
		// 750 s = 12.5 min, valued at -0.02 per 10 min
		assertEquals(-3.0 - 0.025, estimate(withRoutes(true), (p, t, e) -> -2.0, -1.0, config(true, false)), 1e-12);
		assertEquals(0, diagnostics.getIterationCount(ShuttleDiagnostics.FEEDER));
	}

	@Test
	public void testNoStationWaitFromTrainToShuttle() {
		// the shuttle's own waiting time covers the wait after the train (ShuttlePredictor)
		assertEquals(-3.0, estimate(withRoutes(false), (p, t, e) -> -2.0, -1.0, config(true, false)), 1e-12);
	}

	@Test
	public void testStationWaitSwitchedOff() {
		assertEquals(-3.0, estimate(withRoutes(true), (p, t, e) -> -2.0, -1.0, config(false, false)), 1e-12);
	}

	/** One change, in either direction: 0 line switches in the train part become 1. */
	@Test
	public void testTransfer() {
		assertEquals(-3.0 + LINE_SWITCH, estimate(withRoutes(true), (p, t, e) -> -2.0, -1.0, config(false, true)),
				1e-12);
		assertEquals(-3.0 + LINE_SWITCH, estimate(withRoutes(false), (p, t, e) -> -2.0, -1.0, config(false, true)),
				1e-12);
	}

	/** Both terms on (the default): station wait and transfer. */
	@Test
	public void testDefaultsValueBoth() {
		assertEquals(-3.0 - 0.025 + LINE_SWITCH, estimate(withRoutes(true), (p, t, e) -> -2.0, -1.0), 1e-12);
	}

	/**
	 * The changes are added to the line switches inside the train part (the line-switch term is not linear):
	 * shuttle, two trains with one change between them, shuttle: 1 switch becomes 3.
	 */
	@Test
	public void testTransferAddsToLineSwitchesOfTheTrainPart() {
		List<PlanElement> elements = List.of(shuttleLeg(0.0), change(), trainLeg(1500.0), trainLeg(3300.0),
				change(), shuttleLeg(5100.0));
		double expected = LINE_SWITCH * (Math.pow(3, LINE_SWITCH_EXPONENT) - Math.pow(1, LINE_SWITCH_EXPONENT));
		// the shuttle stand-in counts once per shuttle part: -2 (train) - 1 - 1 (two shuttle rides)
		assertEquals(-4.0 + expected, estimate(elements, (p, t, e) -> -2.0, -1.0, config(false, true)), 1e-12);
	}

	/** A part of walking legs only (no shuttle ride) next to the train part is no change and no station wait. */
	@Test
	public void testNoTermsWithoutShuttleRide() {
		assertEquals(-3.0, estimate(elements(), (p, t, e) -> -2.0, -1.0, config(true, true)), 1e-12);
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

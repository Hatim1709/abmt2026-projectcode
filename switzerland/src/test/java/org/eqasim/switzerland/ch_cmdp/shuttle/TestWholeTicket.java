package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eqasim.core.simulation.mode_choice.utilities.predictors.PredictorUtils;
import org.eqasim.core.simulation.mode_choice.utilities.predictors.PtPredictor;
import org.eqasim.core.simulation.mode_choice.utilities.variables.PersonVariables;
import org.eqasim.core.simulation.modes.feeder_drt.router.FeederDrtRoutingModule;
import org.eqasim.core.simulation.modes.feeder_drt.router.FeederDrtRoutingModule.FeederDrtTripSegmentType;
import org.eqasim.switzerland.ch_cmdp.mode_choice.costs.SwissPtCostModel;
import org.eqasim.switzerland.ch_cmdp.mode_choice.costs.pt.SwissPtStageCostCalculator;
import org.eqasim.switzerland.ch_cmdp.mode_choice.costs.pt.ZoneBasedPricing;
import org.eqasim.switzerland.ch_cmdp.mode_choice.parameters.SwissCmdpModeParameters;
import org.eqasim.switzerland.ch_cmdp.mode_choice.parameters.SwissCostParameters;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.estimators.Utils;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.predictors.SwissPersonPredictor;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.variables.SwissPersonVariables;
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
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.pt.routes.DefaultTransitPassengerRoute;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitRouteStop;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.utils.objectattributes.attributable.AttributesImpl;

/**
 * Shuttle + train as one ticket (decision 6). The shuttle runs from A (zone 10) past M (zone 11) to the station B
 * (zone 12); the train runs from B to C (zone 13). One fare network "ov" priced by the number of zones (CHF 3, 4,
 * 5, 6 for 1-4 zones). The train alone costs 2 zones (CHF 4), the whole trip 4 zones (CHF 6): the feeder estimator
 * adds the utility of the CHF 2 difference.
 */
public class TestWholeTicket {
	private static final String MODE = "shuttle_test";
	private static final String FEEDER = "shuttle_test_feeder";
	private static final double[] PRICES = { 3.0, 4.0, 5.0, 6.0 };

	private final Authority ov = new Authority("ov", 1, "zonal");

	private static TransitStopFacility stop(TransitSchedule schedule, String id, double x, String link) {
		TransitStopFacility stop = schedule.getFactory().createTransitStopFacility(
				Id.create(id, TransitStopFacility.class), new Coord(x, 0), false);
		stop.setLinkId(Id.createLinkId(link));
		stop.setName(id);
		return stop;
	}

	private static Network network() {
		Network network = NetworkUtils.createNetwork();
		Node[] nodes = new Node[5];
		for (int i = 0; i < 5; i++) {
			nodes[i] = NetworkUtils.createAndAddNode(network, Id.createNodeId("n" + i), new Coord(1000 * i, 0));
		}
		for (int i = 0; i < 4; i++) {
			Link forward = NetworkUtils.createAndAddLink(network, Id.createLinkId("l" + i + (i + 1)), nodes[i],
					nodes[i + 1], 1000.0, 10.0, 1000.0, 1.0);
			Link backward = NetworkUtils.createAndAddLink(network, Id.createLinkId("l" + (i + 1) + i), nodes[i + 1],
					nodes[i], 1000.0, 10.0, 1000.0, 1.0);
			forward.setAllowedModes(Set.of("car"));
			backward.setAllowedModes(Set.of("car"));
		}
		return network;
	}

	private final TransitSchedule schedule = ScenarioUtils.createScenario(ConfigUtils.createConfig())
			.getTransitSchedule();
	private final ZonalRegistry zones = new ZonalRegistry(List.of(ov), List.of(new Zone(ov, "10", List.of("A")),
			new Zone(ov, "11", List.of("M")), new Zone(ov, "12", List.of("B")), new Zone(ov, "13", List.of("C"))));
	private final ShuttleServices services;
	private final ShuttleFares fares;

	public TestWholeTicket() {
		schedule.addStopFacility(stop(schedule, "A", 0, "l01"));
		schedule.addStopFacility(stop(schedule, "M", 2000, "l12"));
		schedule.addStopFacility(stop(schedule, "B", 4000, "l34"));
		schedule.addStopFacility(stop(schedule, "C", 9000, "rail_c"));

		TransitScheduleFactory factory = schedule.getFactory();
		TransitLine line = factory.createTransitLine(Id.create("rail", TransitLine.class));
		List<TransitRouteStop> stops = new ArrayList<>();
		stops.add(factory.createTransitRouteStop(schedule.getFacilities().get(Id.create("B", TransitStopFacility.class)), 0, 0));
		stops.add(factory.createTransitRouteStop(schedule.getFacilities().get(Id.create("C", TransitStopFacility.class)), 300, 300));
		line.addRoute(factory.createTransitRoute(Id.create("rail_r", TransitRoute.class),
				RouteUtils.createLinkNetworkRouteImpl(Id.createLinkId("l34"), Id.createLinkId("rail_c")), stops, "rail"));
		schedule.addTransitLine(line);

		ShuttleServiceConfigGroup config = new ShuttleServiceConfigGroup();
		config.name = "test";
		config.mode = MODE;
		config.feederMode = FEEDER;
		ShuttleStops shuttleStops = new ShuttleStops(List.of(stop(schedule, "A", 0, "l01"), stop(schedule, "B", 4000, "l34")),
				500.0);
		services = new ShuttleServices(List.of(new ShuttleServices.Service(config, shuttleStops)));
		fares = new ShuttleFares(services, network(), schedule, zones, new NetworkOfDistances());
	}

	private static SwissPtStageCostCalculator calculator() {
		ZoneBasedPricing pricing = new ZoneBasedPricing("ov");
		pricing.setFullPriceList(PRICES);
		pricing.setHalbTaxPriceList(PRICES);
		return new SwissPtStageCostCalculator(Map.of("ov", pricing));
	}

	/** An adult with no pass and an income, as the cost model and the interaction term need. */
	private static SwissPersonPredictor personPredictor() {
		return new SwissPersonPredictor(null) {
			@Override
			public SwissPersonVariables predictVariables(Person person, DiscreteModeChoiceTrip trip,
					List<? extends PlanElement> elements) {
				return new SwissPersonVariables(new PersonVariables(40), new Coord(0, 0), false, false, false, false,
						false, 0, 0, 6000.0, 1, 0, 0.5, "A", true);
			}
		};
	}

	private static Leg leg(String mode, FeederDrtTripSegmentType segment, double departure_s, double travel_s) {
		Leg leg = PopulationUtils.createLeg(mode);
		TripStructureUtils.setRoutingMode(leg, FEEDER);
		leg.getAttributes().putAttribute(FeederDrtRoutingModule.CURRENT_SEGMENT_TYPE_ATTR, segment);
		leg.setDepartureTime(departure_s);
		leg.setTravelTime(travel_s);
		return leg;
	}

	private static List<PlanElement> feederTrip() {
		Leg walkToShuttle = leg("walk", FeederDrtTripSegmentType.DRT, 0, 60);
		Leg shuttle = leg(MODE, FeederDrtTripSegmentType.DRT, 60, 600);
		DrtRoute drtRoute = new DrtRoute(Id.createLinkId("l01"), Id.createLinkId("l34"));
		drtRoute.setDistance(4000.0);
		shuttle.setRoute(drtRoute);

		Activity change = PopulationUtils.createActivityFromCoord(FEEDER + " interaction", new Coord(4000, 0));
		change.setMaximumDuration(0);

		Leg train = leg("pt", FeederDrtTripSegmentType.MAIN, 660, 900);
		DefaultTransitPassengerRoute route = new DefaultTransitPassengerRoute(Id.createLinkId("l34"),
				Id.createLinkId("rail_c"), Id.create("B", TransitStopFacility.class),
				Id.create("C", TransitStopFacility.class), Id.create("rail", TransitLine.class),
				Id.create("rail_r", TransitRoute.class));
		route.setDistance(5000.0);
		route.setBoardingTime(900.0);
		train.setRoute(route);
		return List.of(walkToShuttle, shuttle, change, train);
	}

	private static DiscreteModeChoiceTrip trip(List<PlanElement> elements) {
		Activity origin = PopulationUtils.createActivityFromCoord("home", new Coord(0, 0));
		Activity destination = PopulationUtils.createActivityFromCoord("work", new Coord(9000, 0));
		DiscreteModeChoiceTrip trip = new DiscreteModeChoiceTrip(origin, destination, FEEDER, elements, 0, 0, 0,
				new AttributesImpl());
		trip.setDepartureTime(8 * 3600.0); // as the mode choice sets it; 08:00 is not a Gleis 7 night hour
		return trip;
	}

	@Test
	public void testWholeTripPricedAsOneTicket() {
		SwissPtCostModel model = fares.createCostModel(SwissCostParameters.buildDefault(), personPredictor(),
				calculator());
		Person person = PopulationUtils.getFactory().createPerson(Id.createPersonId("1"));
		List<PlanElement> elements = feederTrip();
		DiscreteModeChoiceTrip trip = trip(elements);

		assertEquals(4.0, model.calculateCost_MU(person, trip, List.of(elements.get(3))), 0.0); // zones 12, 13
		assertEquals(6.0, model.calculateCost_MU(person, trip, fares.forPricing(elements)), 0.0); // zones 10-13
	}

	@Test
	public void testFeederEstimatorAddsTheDifference() {
		SwissCmdpModeParameters parameters = SwissCmdpModeParameters.buildDefault();
		ShuttleFeederUtilityEstimator estimator = new ShuttleFeederUtilityEstimator(Map.of(), Map.of(),
				new ShuttleDiagnostics(), new PtPredictor((p, t, e) -> 0.0),
				new ShuttlePredictor(services, new ShuttleCostModel(services, null, null, null, null)), services,
				parameters, fares, personPredictor(), SwissCostParameters.buildDefault(), calculator());

		Person person = PopulationUtils.getFactory().createPerson(Id.createPersonId("1"));
		List<PlanElement> elements = feederTrip();
		DiscreteModeChoiceTrip trip = trip(elements);

		double interaction = Utils.interaction(PredictorUtils.calculateEuclideanDistance_km(trip), 6000.0, parameters);
		assertEquals(parameters.betaCost_u_MU * interaction * (6.0 - 4.0),
				estimator.estimateWholeTicketUtility(person, trip, elements), 1e-12);
	}
}

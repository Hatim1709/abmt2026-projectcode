package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eqasim.core.simulation.modes.drt.analysis.utils.VehicleRegistry;
import org.eqasim.core.simulation.modes.feeder_drt.analysis.passengers.FeederTripSequenceListener;
import org.eqasim.core.simulation.modes.feeder_drt.config.FeederDrtConfigGroup;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.events.ActivityEndEvent;
import org.matsim.api.core.v01.events.ActivityStartEvent;
import org.matsim.api.core.v01.events.PersonArrivalEvent;
import org.matsim.api.core.v01.events.PersonDepartureEvent;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ControllerConfigGroup;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.controler.events.IterationEndsEvent;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.router.RoutingModule;
import org.matsim.core.router.RoutingRequest;
import org.matsim.core.router.TripRouter;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.scenario.ScenarioUtils;

/**
 * Substitute trip after a rejected shuttle request (decisions 1b and 1c of 12 December): the plan change, the
 * counts file and eqasim's feeder analysis on such a trip. The run itself is tested by the smoke test (one shuttle
 * vehicle in Entre-deux-Lacs, so requests are rejected).
 */
public class TestShuttleSubstituteTrip {
	private static final String SHUTTLE = "shuttle_edl";
	private static final String FEEDER = "shuttle_edl_feeder";
	private static final double REJECTION = 8 * 3600.0 + 600.0;

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	/** Stand-in for a router: records the request and returns fixed legs, or throws. */
	private static class StubRouting implements RoutingModule {
		final String mode;
		final boolean fails;
		final List<RoutingRequest> requests = new ArrayList<>();

		StubRouting(String mode, boolean fails) {
			this.mode = mode;
			this.fails = fails;
		}

		@Override
		public List<? extends PlanElement> calcRoute(RoutingRequest request) {
			requests.add(request);
			if (fails) {
				throw new IllegalStateException("no route");
			}

			PopulationFactory factory = PopulationUtils.getFactory();
			Id<Link> from = request.getFromFacility().getLinkId();
			Id<Link> to = request.getToFacility().getLinkId();
			if (mode.equals("walk")) {
				return List.of(leg(factory, "walk", from, to));
			}

			Id<Link> middle = Id.createLinkId("l23");
			Activity first = PopulationUtils.createStageActivityFromCoordLinkIdAndModePrefix(new Coord(2000, 0),
					middle, "pt");
			Activity second = PopulationUtils.createStageActivityFromCoordLinkIdAndModePrefix(new Coord(4000, 0), to,
					"pt");
			return List.of(leg(factory, "walk", from, middle), first, leg(factory, "pt", middle, to), second,
					leg(factory, "walk", to, to));
		}

		private static Leg leg(PopulationFactory factory, String mode, Id<Link> from, Id<Link> to) {
			Leg leg = factory.createLeg(mode);
			leg.setRoute(RouteUtils.createGenericRouteImpl(from, to));
			return leg;
		}
	}

	private static Network network() {
		Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		Network network = scenario.getNetwork();
		NetworkFactory factory = network.getFactory();
		Node[] nodes = new Node[5];
		for (int i = 0; i < nodes.length; i++) {
			nodes[i] = factory.createNode(Id.createNodeId("n" + i), new Coord(i * 1000.0, 0.0));
			network.addNode(nodes[i]);
		}
		for (int i = 0; i + 1 < nodes.length; i++) {
			network.addLink(factory.createLink(Id.createLinkId("l" + i + (i + 1)), nodes[i], nodes[i + 1]));
			network.addLink(factory.createLink(Id.createLinkId("l" + (i + 1) + i), nodes[i + 1], nodes[i]));
		}
		return network;
	}

	private static Leg leg(String mode, String routingMode, String from, String to, double departure) {
		Leg leg = PopulationUtils.createLeg(mode);
		TripStructureUtils.setRoutingMode(leg, routingMode);
		leg.setRoute(RouteUtils.createGenericRouteImpl(Id.createLinkId(from), Id.createLinkId(to)));
		leg.setDepartureTime(departure);
		return leg;
	}

	private static Activity activity(String type, String link, double x) {
		Activity activity = PopulationUtils.createActivityFromCoordAndLinkId(type, new Coord(x, 0.0),
				Id.createLinkId(link));
		return activity;
	}

	private static Activity stage(String mode, String link, double x) {
		return PopulationUtils.createStageActivityFromCoordLinkIdAndModePrefix(new Coord(x, 0.0),
				Id.createLinkId(link), mode);
	}

	/** home - walk - stop - shuttle - stop - walk - work: a shuttle-only trip. */
	private static Plan shuttleTrip() {
		Person person = PopulationUtils.getFactory().createPerson(Id.createPersonId("p"));
		Plan plan = PopulationUtils.createPlan(person);
		Activity home = activity("home", "l01", 500);
		home.setEndTime(8 * 3600.0);
		plan.addActivity(home);
		plan.addLeg(leg("walk", SHUTTLE, "l01", "l12", 8 * 3600.0));
		plan.addActivity(stage(SHUTTLE, "l12", 1500));
		plan.addLeg(leg(SHUTTLE, SHUTTLE, "l12", "l34", 8 * 3600.0 + 300.0));
		plan.addActivity(stage(SHUTTLE, "l34", 3500));
		plan.addLeg(leg("walk", SHUTTLE, "l34", "l34", 8 * 3600.0 + 1200.0));
		plan.addActivity(activity("work", "l34", 3600));
		return plan;
	}

	private static TripRouter router(StubRouting pt, StubRouting walk) {
		Config config = ConfigUtils.createConfig();
		return new TripRouter.Builder(config).setRoutingModule("pt", pt).setRoutingModule("walk", walk).build();
	}

	@Test
	public void testRestOfTripRoutedByPublicTransportFromThePickupStop() {
		Network network = network();
		StubRouting pt = new StubRouting("pt", false);
		StubRouting walk = new StubRouting("walk", false);
		Plan plan = shuttleTrip();
		List<PlanElement> before = new ArrayList<>(plan.getPlanElements());

		ShuttleSubstituteTrip.Kind kind = new ShuttleSubstituteTrip(router(pt, walk), network, null).replace(plan, 3,
				Id.createLinkId("l12"), REJECTION);

		assertEquals(ShuttleSubstituteTrip.Kind.PT, kind);
		assertEquals(1, pt.requests.size());
		assertEquals(0, walk.requests.size());
		assertEquals(REJECTION, pt.requests.get(0).getDepartureTime(), 0.0);
		assertEquals(Id.createLinkId("l12"), pt.requests.get(0).getFromFacility().getLinkId());
		assertEquals(Id.createLinkId("l34"), pt.requests.get(0).getToFacility().getLinkId());

		List<PlanElement> elements = plan.getPlanElements();
		// home, walk, stop, rejected shuttle leg, stop, walk, pt stop, pt, pt stop, walk, work
		assertEquals(11, elements.size());
		for (int i = 0; i < 4; i++) {
			assertSame(before.get(i), elements.get(i));
		}
		assertSame(before.get(6), elements.get(10));

		Leg rejected = (Leg) elements.get(3);
		assertEquals(SHUTTLE, rejected.getMode());
		assertEquals(Id.createLinkId("l12"), rejected.getRoute().getStartLinkId());
		assertEquals(Id.createLinkId("l12"), rejected.getRoute().getEndLinkId());
		assertEquals(0.0, rejected.getRoute().getDistance(), 0.0);
		assertEquals(300.0, rejected.getTravelTime().seconds(), 0.0);

		Activity stop = (Activity) elements.get(4);
		assertEquals(SHUTTLE + " interaction", stop.getType());
		assertEquals(Id.createLinkId("l12"), stop.getLinkId());

		// The new legs keep the trip's routing mode: the outputs still count the chosen shuttle trip
		for (Leg leg : TripStructureUtils.getLegs(elements)) {
			assertEquals(SHUTTLE, TripStructureUtils.getRoutingMode(leg));
		}
		assertEquals("pt", ((Leg) elements.get(7)).getMode());
		assertEquals(1, TripStructureUtils.getTrips(plan).size());

		// The mobsim sets the start time of every activity it reaches (a lightweight interaction activity refuses)
		for (int i = 4; i < elements.size() - 1; i++) { // the stage activities; the destination is the last
			if (elements.get(i) instanceof Activity activity) {
				activity.setStartTime(REJECTION);
				assertEquals(0.0, activity.getMaximumDuration().seconds(), 0.0);
			}
		}
	}

	@Test
	public void testWalkWhenPublicTransportRoutingFails() {
		StubRouting pt = new StubRouting("pt", true);
		StubRouting walk = new StubRouting("walk", false);
		Plan plan = shuttleTrip();

		ShuttleSubstituteTrip.Kind kind = new ShuttleSubstituteTrip(router(pt, walk), network(), null).replace(plan,
				3, Id.createLinkId("l12"), REJECTION);

		assertEquals(ShuttleSubstituteTrip.Kind.WALK, kind);
		assertEquals(1, walk.requests.size());
		// home, walk, stop, rejected shuttle leg, stop, walk, work
		assertEquals(7, plan.getPlanElements().size());
		assertEquals("walk", ((Leg) plan.getPlanElements().get(5)).getMode());
		assertEquals("work", ((Activity) plan.getPlanElements().get(6)).getType());
	}

	@Test
	public void testNoRouteLeavesThePlanUnchanged() {
		Plan plan = shuttleTrip();
		List<PlanElement> before = new ArrayList<>(plan.getPlanElements());
		Leg shuttle = (Leg) before.get(3);

		ShuttleSubstituteTrip.Kind kind = new ShuttleSubstituteTrip(
				router(new StubRouting("pt", true), new StubRouting("walk", true)), network(), null).replace(plan, 3,
						Id.createLinkId("l12"), REJECTION);

		assertNull(kind);
		assertEquals(before, plan.getPlanElements());
		assertEquals(Id.createLinkId("l34"), shuttle.getRoute().getEndLinkId());
	}

	/** Shuttle as the egress of a feeder trip: the train part before it stays as it was. */
	@Test
	public void testFeederEgressKeepsTheTrainPart() {
		Person person = PopulationUtils.getFactory().createPerson(Id.createPersonId("p"));
		Plan plan = PopulationUtils.createPlan(person);
		Activity home = activity("home", "l01", 500);
		home.setEndTime(7 * 3600.0);
		plan.addActivity(home);
		plan.addLeg(leg("walk", FEEDER, "l01", "l01", 7 * 3600.0));
		plan.addActivity(stage("pt", "l01", 500));
		plan.addLeg(leg("pt", FEEDER, "l01", "l23", 7 * 3600.0 + 100.0));
		plan.addActivity(stage(FEEDER, "l23", 2500));
		plan.addLeg(leg(SHUTTLE, FEEDER, "l23", "l34", 8 * 3600.0 + 300.0));
		plan.addActivity(stage(SHUTTLE, "l34", 3500));
		plan.addLeg(leg("walk", FEEDER, "l34", "l34", 8 * 3600.0 + 1200.0));
		plan.addActivity(activity("work", "l34", 3600));
		List<PlanElement> before = new ArrayList<>(plan.getPlanElements());

		ShuttleSubstituteTrip.Kind kind = new ShuttleSubstituteTrip(
				router(new StubRouting("pt", false), new StubRouting("walk", false)), network(), null).replace(plan, 5,
						Id.createLinkId("l23"), REJECTION);

		assertEquals(ShuttleSubstituteTrip.Kind.PT, kind);
		for (int i = 0; i < 6; i++) {
			assertSame(before.get(i), plan.getPlanElements().get(i));
		}
		assertEquals(SHUTTLE + " interaction", ((Activity) plan.getPlanElements().get(6)).getType());
		assertEquals("work", ((Activity) plan.getPlanElements().get(plan.getPlanElements().size() - 1)).getType());
		for (Leg leg : TripStructureUtils.getLegs(plan)) {
			assertEquals(FEEDER, TripStructureUtils.getRoutingMode(leg));
		}
	}

	@Test
	public void testCountsWrittenPerIteration() throws Exception {
		File output = folder.newFolder("output");
		ShuttleSubstitutes substitutes = new ShuttleSubstitutes(new OutputDirectoryHierarchy(output.getPath(),
				OutputDirectoryHierarchy.OverwriteFileSetting.overwriteExistingFiles,
				ControllerConfigGroup.CompressionType.none));

		substitutes.record(SHUTTLE, SHUTTLE, "pt");
		substitutes.record(SHUTTLE, SHUTTLE, "pt");
		substitutes.record(SHUTTLE, FEEDER, ShuttleSubstitutes.ABORTED);
		assertEquals(Map.of(SHUTTLE + ";" + SHUTTLE + ";pt", 2, SHUTTLE + ";" + FEEDER + ";aborted", 1),
				substitutes.snapshot());
		substitutes.notifyIterationEnds(new IterationEndsEvent(null, 0, false));

		substitutes.record(SHUTTLE, SHUTTLE, "walk");
		substitutes.notifyIterationEnds(new IterationEndsEvent(null, 1, false));
		substitutes.notifyIterationEnds(new IterationEndsEvent(null, 2, true));

		List<String> lines = Files.readAllLines(new File(output, ShuttleSubstitutes.FILE).toPath());
		assertEquals(List.of("iteration;drt_mode;trip_mode;outcome;travellers",
				"0;shuttle_edl;shuttle_edl;pt;2",
				"0;shuttle_edl;shuttle_edl_feeder;aborted;1",
				"1;shuttle_edl;shuttle_edl;walk;1"), lines);
	}

	/** Events of a feeder trip whose shuttle leg ends without a vehicle (a substitute trip follows). */
	private static void feederTripWithUnservedShuttle(FeederTripSequenceListener listener, boolean withRejection) {
		Id<Person> person = Id.createPersonId("p");
		Id<Link> home = Id.createLinkId("l01");
		Id<Link> stop = Id.createLinkId("l12");
		double t = 8 * 3600.0;
		listener.handleEvent(new ActivityEndEvent(t, person, home, null, "home"));
		listener.handleEvent(new PersonDepartureEvent(t, person, home, "walk", FEEDER));
		listener.handleEvent(new PersonArrivalEvent(t + 60, person, stop, "walk"));
		listener.handleEvent(new ActivityStartEvent(t + 60, person, stop, null, SHUTTLE + " interaction"));
		listener.handleEvent(new ActivityEndEvent(t + 60, person, stop, null, SHUTTLE + " interaction"));
		listener.handleEvent(new PersonDepartureEvent(t + 60, person, stop, SHUTTLE, FEEDER));
		if (withRejection) {
			listener.handleEvent(new PassengerRequestRejectedEvent(t + 60, SHUTTLE,
					Id.create("shuttle_edl_0", Request.class), List.of(person), "no_insertion_found"));
		}
		listener.handleEvent(new PersonArrivalEvent(t + 61, person, stop, SHUTTLE));
		listener.handleEvent(new ActivityStartEvent(t + 61, person, stop, null, SHUTTLE + " interaction"));
		listener.handleEvent(new ActivityEndEvent(t + 61, person, stop, null, SHUTTLE + " interaction"));
		listener.handleEvent(new PersonDepartureEvent(t + 61, person, stop, "walk", FEEDER));
		listener.handleEvent(new PersonArrivalEvent(t + 200, person, stop, "walk"));
		listener.handleEvent(new ActivityStartEvent(t + 200, person, stop, null, "pt interaction"));
		listener.handleEvent(new ActivityEndEvent(t + 300, person, stop, null, "pt interaction"));
		listener.handleEvent(new PersonDepartureEvent(t + 300, person, stop, "pt", FEEDER));
		listener.handleEvent(new PersonArrivalEvent(t + 900, person, Id.createLinkId("l34"), "pt"));
		listener.handleEvent(new ActivityStartEvent(t + 900, person, Id.createLinkId("l34"), null, "work"));
	}

	private static FeederTripSequenceListener feederListener() {
		FeederDrtConfigGroup feeder = new FeederDrtConfigGroup();
		feeder.mode = FEEDER;
		feeder.accessEgressModeName = SHUTTLE;
		feeder.ptModeName = "pt";
		return new FeederTripSequenceListener(Map.of(FEEDER, feeder), new VehicleRegistry(), network());
	}

	@Test
	public void testFeederAnalysisSkipsRejectedFeederTrip() {
		FeederTripSequenceListener listener = feederListener();
		feederTripWithUnservedShuttle(listener, true);
		assertTrue(listener.getItemsList().isEmpty());
	}

	/** Why the feeder analysis needed the change: without the rejection it stops on the unserved shuttle leg. */
	@Test(expected = IllegalStateException.class)
	public void testFeederAnalysisFailsWithoutTheRejection() {
		feederTripWithUnservedShuttle(feederListener(), false);
	}
}

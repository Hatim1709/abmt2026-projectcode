package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Population;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceModel;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.candidates.DefaultTripCandidate;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.candidates.TripCandidate;
import org.matsim.contribs.discrete_mode_choice.replanning.TripListConverter;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.events.BeforeMobsimEvent;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.pt.routes.DefaultTransitPassengerRoute;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

/**
 * Decision 5 of 12 December: plans that bypass the mode choice (routes from iteration 0, ReRoute) are checked with
 * the waiting rule before every mobsim; from iteration 1 on, plans that break it go through the mode choice once.
 */
public class TestWaitRuleLeakCheck {
	private static final double LIMIT_S = 3600.0;

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	/** Mode choice stand-in: walks every trip, or finds no feasible choice. */
	private static class StubModel implements DiscreteModeChoiceModel {
		final boolean feasible;
		int calls = 0;

		StubModel(boolean feasible) {
			this.feasible = feasible;
		}

		@Override
		public List<TripCandidate> chooseModes(Person person, List<DiscreteModeChoiceTrip> trips,
				java.util.Random random) throws NoFeasibleChoiceException {
			calls++;
			if (!feasible) {
				throw new NoFeasibleChoiceException("none");
			}
			List<TripCandidate> candidates = new ArrayList<>();
			for (int i = 0; i < trips.size(); i++) {
				candidates.add(new DefaultTripCandidate(0.0, "walk", 600.0));
			}
			return candidates;
		}
	}

	private static Leg pt(double departure_s, double wait_s) {
		DefaultTransitPassengerRoute route = new DefaultTransitPassengerRoute(Id.createLinkId("a"),
				Id.createLinkId("b"), Id.create("s1", TransitStopFacility.class),
				Id.create("s2", TransitStopFacility.class), Id.create("l", TransitLine.class),
				Id.create("r", TransitRoute.class));
		route.setBoardingTime(departure_s + wait_s);
		Leg leg = PopulationUtils.createLeg("pt");
		TripStructureUtils.setRoutingMode(leg, "pt");
		leg.setRoute(route);
		leg.setDepartureTime(departure_s);
		leg.setTravelTime(wait_s + 600.0);
		return leg;
	}

	private static Leg walk(double departure_s) {
		Leg leg = PopulationUtils.createLeg("walk");
		TripStructureUtils.setRoutingMode(leg, "pt");
		leg.setDepartureTime(departure_s);
		leg.setTravelTime(120.0);
		return leg;
	}

	/** origin - walk - stop - pt (with the given first wait) - stop - walk - work */
	private static Person person(Population population, String id, String originType, double wait_s) {
		Person person = population.getFactory().createPerson(Id.createPersonId(id));
		Plan plan = PopulationUtils.createPlan(person);
		Activity origin = PopulationUtils.createActivityFromCoordAndLinkId(originType, new Coord(0, 0),
				Id.createLinkId("a"));
		origin.setEndTime(8 * 3600.0);
		plan.addActivity(origin);
		plan.addLeg(walk(8 * 3600.0));
		plan.addActivity(PopulationUtils.createStageActivityFromCoordLinkIdAndModePrefix(new Coord(0, 0),
				Id.createLinkId("a"), "pt"));
		plan.addLeg(pt(8 * 3600.0 + 120.0, wait_s));
		plan.addActivity(PopulationUtils.createStageActivityFromCoordLinkIdAndModePrefix(new Coord(5000, 0),
				Id.createLinkId("b"), "pt"));
		plan.addLeg(walk(8 * 3600.0 + 1000.0 + wait_s));
		plan.addActivity(PopulationUtils.createActivityFromCoordAndLinkId("work", new Coord(5000, 0),
				Id.createLinkId("b")));
		person.addPlan(plan);
		person.setSelectedPlan(plan);
		population.addPerson(person);
		return person;
	}

	private static Population population() {
		Population population = ScenarioUtils.createScenario(ConfigUtils.createConfig()).getPopulation();
		person(population, "ok", "home", 600.0);
		person(population, "long", "home", 5400.0);
		person(population, "outside", "outside", 5400.0); // exempt
		return population;
	}

	private static WaitRuleLeakCheck check(Population population, boolean fix, StubModel model, File output) {
		return new WaitRuleLeakCheck(population, LIMIT_S, LIMIT_S, fix, () -> model, TripListConverter::new, 2, 0,
				1234L, () -> new File(output, WaitRuleLeakCheck.FILE).toPath());
	}

	@Test
	public void testIterationZeroIsOnlyCounted() throws Exception {
		Population population = population();
		StubModel model = new StubModel(true);
		List<PlanElement> before = new ArrayList<>(
				population.getPersons().get(Id.createPersonId("long")).getSelectedPlan().getPlanElements());

		WaitRuleLeakCheck.Counts counts = check(population, true, model, folder.getRoot()).check(0);

		assertEquals(new WaitRuleLeakCheck.Counts(3, 1, 1, 0, 0, 0, 0), counts);
		assertEquals(0, model.calls);
		assertEquals(before,
				population.getPersons().get(Id.createPersonId("long")).getSelectedPlan().getPlanElements());
	}

	@Test
	public void testBreakingPlanGoesThroughModeChoiceOnce() throws Exception {
		Population population = population();
		StubModel model = new StubModel(true);
		Plan ok = population.getPersons().get(Id.createPersonId("ok")).getSelectedPlan();
		Plan outside = population.getPersons().get(Id.createPersonId("outside")).getSelectedPlan();
		List<PlanElement> okBefore = new ArrayList<>(ok.getPlanElements());
		List<PlanElement> outsideBefore = new ArrayList<>(outside.getPlanElements());

		WaitRuleLeakCheck.Counts counts = check(population, true, model, folder.getRoot()).check(1);

		assertEquals(new WaitRuleLeakCheck.Counts(3, 1, 1, 1, 1, 0, 0), counts);
		assertEquals(1, model.calls);
		Plan fixed = population.getPersons().get(Id.createPersonId("long")).getSelectedPlan();
		List<Leg> legs = TripStructureUtils.getLegs(fixed);
		assertEquals(1, legs.size());
		assertEquals("walk", legs.get(0).getMode());
		assertEquals(okBefore, ok.getPlanElements());
		assertEquals(outsideBefore, outside.getPlanElements());
		assertSame(fixed, population.getPersons().get(Id.createPersonId("long")).getSelectedPlan());
	}

	@Test
	public void testNoFeasibleChoiceLeavesThePlan() throws Exception {
		Population population = population();
		Plan plan = population.getPersons().get(Id.createPersonId("long")).getSelectedPlan();
		List<PlanElement> before = new ArrayList<>(plan.getPlanElements());

		WaitRuleLeakCheck.Counts counts = check(population, true, new StubModel(false), folder.getRoot()).check(1);

		assertEquals(new WaitRuleLeakCheck.Counts(3, 1, 1, 1, 0, 0, 1), counts);
		assertEquals(before, plan.getPlanElements());
	}

	@Test
	public void testCountOnlyWhenSwitchedOff() throws Exception {
		Population population = population();
		StubModel model = new StubModel(true);

		WaitRuleLeakCheck.Counts counts = check(population, false, model, folder.getRoot()).check(3);

		assertEquals(new WaitRuleLeakCheck.Counts(3, 1, 1, 0, 0, 0, 0), counts);
		assertEquals(0, model.calls);
	}

	@Test
	public void testCountsWrittenPerIteration() throws Exception {
		Population population = population();
		WaitRuleLeakCheck check = check(population, true, new StubModel(true), folder.getRoot());

		check.notifyBeforeMobsim(new BeforeMobsimEvent(null, 0, false));
		check.notifyBeforeMobsim(new BeforeMobsimEvent(null, 1, false));
		check.notifyBeforeMobsim(new BeforeMobsimEvent(null, 2, true));

		List<String> lines = Files.readAllLines(new File(folder.getRoot(), WaitRuleLeakCheck.FILE).toPath());
		assertEquals(List.of(
				"iteration;plans_checked;plans_breaking;trips_breaking;sent_to_mode_choice;fixed;still_breaking;no_feasible_choice",
				"0;3;1;1;0;0;0;0", "1;3;1;1;1;1;0;0", "2;3;0;0;0;0;0;0"), lines);
	}
}

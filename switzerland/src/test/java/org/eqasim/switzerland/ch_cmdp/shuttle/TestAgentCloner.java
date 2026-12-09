package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.Population;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.households.Household;
import org.matsim.households.HouseholdImpl;
import org.matsim.households.HouseholdsImpl;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

/**
 * Cloning on a made-up scenario: household 7 with people 101 and 102 (numeric ids, as in the scenario) and a
 * freight agent "freight_1" without household. Largest numeric person id 102 (3 digits): copy k of person 101
 * is k * 1000 + 101.
 */
public class TestAgentCloner {
	private static final double HOME_END = 8 * 3600.0;

	static Scenario createScenario() {
		Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		Population population = scenario.getPopulation();

		VehicleType car = VehicleUtils.createVehicleType(Id.create("car", VehicleType.class));
		scenario.getVehicles().addVehicleType(car);

		HouseholdImpl household = new HouseholdImpl(Id.create("7", Household.class));
		household.getAttributes().putAttribute("numberOfCars", "1");

		for (String name : new String[] { "101", "102", "freight_1" }) {
			Person person = population.getFactory().createPerson(Id.createPersonId(name));
			person.getAttributes().putAttribute("age", 40);

			Id<Vehicle> vehicleId = Id.createVehicleId(name + ":car");
			scenario.getVehicles().addVehicle(VehicleUtils.createVehicle(vehicleId, car));
			VehicleUtils.insertVehicleIdsIntoPersonAttributes(person, Map.of("car", vehicleId));

			Plan plan = PopulationUtils.createPlan();
			Activity home = PopulationUtils.createActivityFromLinkId("home", Id.createLinkId("a"));
			home.setEndTime(HOME_END);
			plan.addActivity(home);

			Leg leg = PopulationUtils.createLeg("car");
			leg.setDepartureTime(HOME_END);
			NetworkRoute route = RouteUtils.createLinkNetworkRouteImpl(Id.createLinkId("a"), Id.createLinkId("b"));
			route.setVehicleId(vehicleId);
			leg.setRoute(route);
			plan.addLeg(leg);

			plan.addActivity(PopulationUtils.createActivityFromLinkId("work", Id.createLinkId("b")));
			person.addPlan(plan);
			population.addPerson(person);

			if (!name.startsWith("freight")) {
				household.addMemberId(person.getId());
			}
		}

		((HouseholdsImpl) scenario.getHouseholds()).addHousehold(household);
		return scenario;
	}

	private static double homeEnd(Person person) {
		return ((Activity) person.getSelectedPlan().getPlanElements().get(0)).getEndTime().seconds();
	}

	private static Leg leg(Person person) {
		return (Leg) person.getSelectedPlan().getPlanElements().get(1);
	}

	@Test
	public void testIntegerFactor() {
		Scenario scenario = createScenario();
		AgentCloner cloner = new AgentCloner(scenario.getPopulation(), scenario.getHouseholds(),
				scenario.getVehicles(), 600.0, 1);
		cloner.run(3.0);

		// Three copies (the original included) of everything
		assertEquals(9, scenario.getPopulation().getPersons().size());
		assertEquals(3, scenario.getHouseholds().getHouseholds().size());
		assertEquals(9, scenario.getVehicles().getVehicles().size());

		// The copy of the household holds the copies of its members
		Household copy = scenario.getHouseholds().getHouseholds().get(Id.create("27", Household.class));
		assertNotNull(copy);
		assertEquals("1", copy.getAttributes().getAttribute("numberOfCars"));
		assertTrue(copy.getMemberIds().contains(Id.createPersonId("2101")));
		assertTrue(copy.getMemberIds().contains(Id.createPersonId("2102")));

		Person p1 = scenario.getPopulation().getPersons().get(Id.createPersonId("101"));
		Person p1c = scenario.getPopulation().getPersons().get(Id.createPersonId("2101"));
		Person p2c = scenario.getPopulation().getPersons().get(Id.createPersonId("2102"));

		// Attributes copied, own vehicle of the same type, routes use it
		assertEquals(40, p1c.getAttributes().getAttribute("age"));
		Id<Vehicle> vehicleId = VehicleUtils.getVehicleId(p1c, "car");
		assertEquals("2101:car", vehicleId.toString());
		assertEquals("car", scenario.getVehicles().getVehicles().get(vehicleId).getType().getId().toString());
		assertEquals(vehicleId, ((NetworkRoute) leg(p1c).getRoute()).getVehicleId());

		// Same shift for both members, within the limit, applied to activities and legs alike
		double shift = homeEnd(p1c) - HOME_END;
		assertTrue(Math.abs(shift) <= 600.0);
		assertTrue(Math.abs(shift) > 0.0);
		assertEquals(shift, homeEnd(p2c) - HOME_END, 1e-9);
		assertEquals(homeEnd(p1c), leg(p1c).getDepartureTime().seconds(), 1e-9);

		// The original is unchanged
		assertEquals(HOME_END, homeEnd(p1), 0.0);
		assertEquals("101:car", VehicleUtils.getVehicleId(p1, "car").toString());
		assertEquals("101:car", ((NetworkRoute) leg(p1).getRoute()).getVehicleId().toString());

		// The agent without household is copied on its own
		assertNotNull(scenario.getPopulation().getPersons().get(Id.createPersonId("freight_1_c1")));
		assertNotNull(scenario.getVehicles().getVehicles().get(Id.createVehicleId("freight_1_c1:car")));
	}

	/**
	 * Adds a second plan to person 101 and selects it, as in the baseline's output plans (an agent that replanned in
	 * the last iteration holds its old plan and the new, selected one). Its home activity ends an hour later and
	 * its leg is a walk leg, so it can be told apart from the first plan. Also gives 101 a calibrated car constant.
	 */
	static Plan addSelectedSecondPlan(Scenario scenario) {
		Person person = scenario.getPopulation().getPersons().get(Id.createPersonId("101"));
		person.getAttributes().putAttribute("carASC", 0.7);
		person.getSelectedPlan().setScore(-3.0);

		Plan plan = PopulationUtils.createPlan();
		Activity home = PopulationUtils.createActivityFromLinkId("home", Id.createLinkId("a"));
		home.setEndTime(HOME_END + 3600.0);
		plan.addActivity(home);
		Leg leg = PopulationUtils.createLeg("walk");
		leg.setDepartureTime(HOME_END + 3600.0);
		plan.addLeg(leg);
		plan.addActivity(PopulationUtils.createActivityFromLinkId("work", Id.createLinkId("b")));
		plan.setScore(5.0);

		person.addPlan(plan);
		person.setSelectedPlan(plan);
		return plan;
	}

	@Test
	public void testOnlySelectedPlanKept() {
		Scenario scenario = createScenario();
		Plan selected = addSelectedSecondPlan(scenario);

		AgentCloner cloner = new AgentCloner(scenario.getPopulation(), scenario.getHouseholds(),
				scenario.getVehicles(), 600.0, 1);
		cloner.run(2.0);
		assertEquals(1, cloner.getRemovedPlans());

		// Every agent, original or copy, starts with one plan
		for (Person person : scenario.getPopulation().getPersons().values()) {
			assertEquals(person.getId().toString(), 1, person.getPlans().size());
		}

		// The original keeps its selected plan (not the first one), with its score
		Person original = scenario.getPopulation().getPersons().get(Id.createPersonId("101"));
		assertSame(selected, original.getSelectedPlan());
		assertEquals(5.0, original.getSelectedPlan().getScore(), 0.0);

		// The copy has the selected plan (walk leg, home until 9:00 +/- shift), its score and the car constant
		Person copy = scenario.getPopulation().getPersons().get(Id.createPersonId("1101"));
		assertEquals("walk", leg(copy).getMode());
		assertEquals(HOME_END + 3600.0, homeEnd(copy), 600.0);
		assertEquals(5.0, copy.getSelectedPlan().getScore(), 0.0);
		assertEquals(0.7, copy.getAttributes().getAttribute("carASC"));
	}

	@Test
	public void testFactorOne() {
		Scenario scenario = createScenario();
		addSelectedSecondPlan(scenario);

		AgentCloner cloner = new AgentCloner(scenario.getPopulation(), scenario.getHouseholds(),
				scenario.getVehicles(), 600.0, 1);
		cloner.run(1.0);

		// No copies, but still one plan per agent and no shift
		assertEquals(3, scenario.getPopulation().getPersons().size());
		assertEquals(1, scenario.getHouseholds().getHouseholds().size());
		assertEquals(3, scenario.getVehicles().getVehicles().size());
		assertEquals(1, cloner.getRemovedPlans());
		Person original = scenario.getPopulation().getPersons().get(Id.createPersonId("101"));
		assertEquals(1, original.getPlans().size());
		assertEquals(HOME_END + 3600.0, homeEnd(original), 0.0);
	}

	@Test
	public void testIds() {
		assertEquals(1000, AgentCloner.idStep(List.of("101", "102", "freight_1")));
		assertEquals(10_000_000, AgentCloner.idStep(List.of("1234567")));
		assertEquals(1, AgentCloner.idStep(List.of("freight_1")));
		assertEquals("11234567", AgentCloner.cloneId("1234567", 1, 10_000_000));
		assertEquals("121234567", AgentCloner.cloneId("1234567", 12, 10_000_000));
		assertEquals("freight_1_c3", AgentCloner.cloneId("freight_1", 3, 1000));
		// A copy made by eqasim's cross-border calibration (not in the baseline, but possible in principle)
		assertEquals("123_cbexpand5_c2", AgentCloner.cloneId("123_cbexpand5", 2, 1000));
	}

	@Test
	public void testFractionalFactor() {
		Scenario scenario = createScenario();
		AgentCloner cloner = new AgentCloner(scenario.getPopulation(), scenario.getHouseholds(),
				scenario.getVehicles(), 600.0, 1);

		int draws = 100_000;
		long total = 0;

		for (int i = 0; i < draws; i++) {
			int copies = cloner.numberOfCopies(12.5);
			assertTrue(copies == 12 || copies == 13);
			total += copies;
		}

		assertEquals(12.5, (double) total / draws, 0.01);
	}

	@Test
	public void testShiftNeverNegative() {
		Plan plan = PopulationUtils.createPlan();
		Activity home = PopulationUtils.createActivityFromLinkId("home", Id.createLinkId("a"));
		home.setEndTime(120.0);
		plan.addActivity(home);

		AgentCloner.shift(plan, -600.0);
		assertEquals(0.0, home.getEndTime().seconds(), 0.0);
	}
}

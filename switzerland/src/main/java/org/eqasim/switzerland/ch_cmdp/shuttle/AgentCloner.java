package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Population;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.households.Household;
import org.matsim.households.HouseholdImpl;
import org.matsim.households.Households;
import org.matsim.households.HouseholdsImpl;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleUtils;
import org.matsim.vehicles.Vehicles;

/**
 * Scales a sample up by copying agents ("cloning"), e.g. the 10% sample to 100% with factor 10.
 *
 * <p>Why: a shuttle with a few vehicles serves individual people. In a 10% sample each agent stands for ten
 * people, but a vehicle can still pick up only one agent per seat, so fleet size, pooling and waiting times
 * would be wrong. With the full number of agents, one agent is one person.
 *
 * <p>How:
 * <ul>
 * <li>First, every agent keeps only its selected plan. The agents come from the baseline's output plans, where an
 * agent that replanned in the last iteration holds two plans (the plan memory is 1, and MATSim removes surplus
 * plans before replanning, not after). Only the selected plan is ever executed, and the first replanning of our
 * run would drop the other one, so this changes nothing in the simulation; it makes originals and copies start
 * alike. Plan scores are kept (copies get their original's): with a scoring learning rate of 1 and no
 * score-based plan selection (KeepLastSelected, mode choice, ReRoute; removal of the non-selected plan) they have
 * no effect.</li>
 * <li>Whole households are copied, so that household attributes (number of cars, income) stay consistent with
 * the members; agents without a household (freight, cross-border) are copied one by one.</li>
 * <li>Number of copies per household, the original included: the integer part of the factor, plus one more with
 * a probability equal to the fractional part (factor 12.5: 12 or 13 copies, 12.5 on average).</li>
 * <li>A copy gets a new id, all attributes of the original (age, travel passes, calibrated car constant, ...)
 * and a copy of its selected plan. Ids must stay numbers: with "fixed" random numbers, the mode choice reads
 * the person id as a number (Long.parseLong in MultinomialLogitSelector). Copy k of a numeric id gets
 * k * 10^d + id, where d is the number of digits of the largest numeric id: with d = 7, person 1234567
 * becomes 11234567, 21234567, ... (the original id is still readable at the end). Each copy so draws its own
 * random numbers in the mode choice, and does not simply repeat the original's choices. Non-numeric ids (e.g.
 * freight agents, which do not choose modes) get "_c" and the copy number: freight_7 becomes freight_7_c1.
 * Households are numbered in the same way.</li>
 * <li>The plan of each household copy is shifted in time by one random amount, uniform in
 * [-maxShift, +maxShift] and the same for all members (so household members still travel together). Without
 * the shift, the copies would ask for the shuttle at exactly the same second.</li>
 * <li>Each copy gets its own vehicles (same type as the original's), because a vehicle can be driven by only one
 * agent at a time; vehicle references in the copy's routes are updated. A vehicle id that starts with the
 * owner's id (1234567:car) gets the copy's id instead (11234567:car); other vehicle ids get "_c" and the copy
 * number.</li>
 * </ul>
 * Apart from losing their non-selected plans, the originals stay unchanged.
 */
public class AgentCloner {
	/** Person attribute under which MATSim keeps a person's vehicle for each mode. */
	static final String VEHICLES_ATTRIBUTE = "vehicles";

	private final Population population;
	private final Households households;
	private final Vehicles vehicles;
	private final Random random;
	private final double maxShift_s;

	private long personIdStep = 1; // 10^d, see the class description; set in run()
	private long householdIdStep = 1;

	private int removedPlans = 0;
	private int clonedPersons = 0;
	private int clonedHouseholds = 0;
	private int clonedVehicles = 0;

	public AgentCloner(Population population, Households households, Vehicles vehicles, double maxShift_s,
			long seed) {
		this.population = population;
		this.households = households;
		this.vehicles = vehicles;
		this.maxShift_s = maxShift_s;
		this.random = new Random(seed);
	}

	/** Adds the copies to the population, households and vehicles given in the constructor. */
	public void run(double factor) {
		if (factor < 1.0) {
			throw new IllegalArgumentException("The factor must be at least 1 (the original counts as one copy)");
		}

		removedPlans = keepOnlySelectedPlans(population);

		// Collect first, then add, so that copies are never copied again
		List<Household> originalHouseholds = new ArrayList<>(households.getHouseholds().values());
		Set<Id<Person>> inHousehold = new HashSet<>();
		originalHouseholds.forEach(h -> inHousehold.addAll(h.getMemberIds()));
		List<Person> withoutHousehold = new ArrayList<>();
		for (Person person : population.getPersons().values()) {
			if (!inHousehold.contains(person.getId())) {
				withoutHousehold.add(person);
			}
		}

		personIdStep = idStep(population.getPersons().keySet().stream().map(Object::toString).toList());
		householdIdStep = idStep(originalHouseholds.stream().map(h -> h.getId().toString()).toList());

		for (Household household : originalHouseholds) {
			int copies = numberOfCopies(factor);

			for (int k = 1; k < copies; k++) {
				cloneHousehold(household, k, drawShift());
			}
		}

		for (Person person : withoutHousehold) {
			int copies = numberOfCopies(factor);

			for (int k = 1; k < copies; k++) {
				clonePerson(person, k, drawShift(), new HashMap<>());
			}
		}
	}

	/**
	 * Removes every plan except the selected one, see the class description.
	 *
	 * @return the number of plans removed
	 */
	static int keepOnlySelectedPlans(Population population) {
		int removed = 0;

		for (Person person : population.getPersons().values()) {
			Plan selected = person.getSelectedPlan();

			if (selected == null) {
				throw new IllegalStateException("Person " + person.getId() + " has no selected plan");
			}

			for (Plan plan : new ArrayList<>(person.getPlans())) {
				if (plan != selected) {
					person.removePlan(plan);
					removed++;
				}
			}
		}

		return removed;
	}

	/** Copies including the original: floor(factor), plus one with probability of the fractional part. */
	int numberOfCopies(double factor) {
		int copies = (int) Math.floor(factor);
		return random.nextDouble() < factor - copies ? copies + 1 : copies;
	}

	private double drawShift() {
		return (2.0 * random.nextDouble() - 1.0) * maxShift_s;
	}

	/** 10^d with d the number of digits of the largest numeric id (1 if no id is numeric). */
	static long idStep(List<String> ids) {
		long max = -1;

		for (String id : ids) {
			if (isNumeric(id)) {
				max = Math.max(max, Long.parseLong(id));
			}
		}

		return max < 0 ? 1 : (long) Math.pow(10, String.valueOf(max).length());
	}

	private static boolean isNumeric(String id) {
		return !id.isEmpty() && id.length() < 15 && id.chars().allMatch(Character::isDigit);
	}

	/** Id of copy k, see the class description. */
	static String cloneId(String id, int k, long step) {
		return isNumeric(id) ? String.valueOf(k * step + Long.parseLong(id)) : id + "_c" + k;
	}

	private void cloneHousehold(Household original, int k, double shift_s) {
		HouseholdImpl copy = new HouseholdImpl(
				Id.create(cloneId(original.getId().toString(), k, householdIdStep), Household.class));

		if (households.getHouseholds().containsKey(copy.getId())) {
			throw new IllegalStateException("Household id " + copy.getId() + " exists already");
		}

		copy.setIncome(original.getIncome());
		original.getAttributes().getAsMap().forEach(copy.getAttributes()::putAttribute);

		Map<Id<Vehicle>, Id<Vehicle>> vehicleIds = new HashMap<>();

		for (Id<Person> memberId : original.getMemberIds()) {
			Person member = population.getPersons().get(memberId);

			if (member != null) { // the households file may list people who are not in the sample
				copy.addMemberId(clonePerson(member, k, shift_s, vehicleIds).getId());
			}
		}

		if (original.getVehicleIds() != null) {
			for (Id<Vehicle> vehicleId : original.getVehicleIds()) {
				copy.addVehicleId(vehicleIds.getOrDefault(vehicleId, vehicleId));
			}
		}

		((HouseholdsImpl) households).addHousehold(copy);
		clonedHouseholds++;
	}

	/**
	 * @param vehicleIds filled with original vehicle id -> id of the copy's vehicle
	 */
	private Person clonePerson(Person original, int k, double shift_s, Map<Id<Vehicle>, Id<Vehicle>> vehicleIds) {
		Person copy = population.getFactory()
				.createPerson(Id.createPersonId(cloneId(original.getId().toString(), k, personIdStep)));

		if (population.getPersons().containsKey(copy.getId())) {
			throw new IllegalStateException("Person id " + copy.getId() + " exists already");
		}

		for (Map.Entry<String, Object> attribute : original.getAttributes().getAsMap().entrySet()) {
			if (!attribute.getKey().equals(VEHICLES_ATTRIBUTE)) {
				copy.getAttributes().putAttribute(attribute.getKey(), attribute.getValue());
			}
		}

		// Own vehicles, same types
		if (original.getAttributes().getAttribute(VEHICLES_ATTRIBUTE) != null) {
			Map<String, Id<Vehicle>> modeVehicles = new HashMap<>();

			for (Map.Entry<String, Id<Vehicle>> entry : VehicleUtils.getVehicleIds(original).entrySet()) {
				Id<Vehicle> newId = vehicleIds.computeIfAbsent(entry.getValue(),
						id -> copyVehicle(id, original.getId().toString(), copy.getId().toString(), k));
				modeVehicles.put(entry.getKey(), newId);
			}

			VehicleUtils.insertVehicleIdsIntoPersonAttributes(copy, modeVehicles);
		}

		// Selected plan, shifted in time, with the new vehicles in the routes
		Plan plan = PopulationUtils.createPlan();
		PopulationUtils.copyFromTo(original.getSelectedPlan(), plan);
		plan.setScore(original.getSelectedPlan().getScore()); // explicit, so copies and originals start alike
		shift(plan, shift_s);

		for (PlanElement element : plan.getPlanElements()) {
			// Only network routes (car, truck, ...) name a vehicle
			if (element instanceof Leg leg && leg.getRoute() instanceof NetworkRoute route
					&& route.getVehicleId() != null) {
				route.setVehicleId(vehicleIds.getOrDefault(route.getVehicleId(), route.getVehicleId()));
			}
		}

		copy.addPlan(plan);
		copy.setSelectedPlan(plan);
		population.addPerson(copy);
		clonedPersons++;
		return copy;
	}

	private Id<Vehicle> copyVehicle(Id<Vehicle> originalId, String ownerId, String newOwnerId, int k) {
		Vehicle original = vehicles.getVehicles().get(originalId);

		if (original == null) {
			throw new IllegalStateException("Vehicle " + originalId + " of a person is not in the vehicles file");
		}

		String id = originalId.toString();
		String newId = id.startsWith(ownerId + ":") ? newOwnerId + id.substring(ownerId.length()) : id + "_c" + k;

		if (vehicles.getVehicles().containsKey(Id.createVehicleId(newId))) {
			throw new IllegalStateException("Vehicle id " + newId + " exists already");
		}

		Vehicle copy = VehicleUtils.createVehicle(Id.createVehicleId(newId), original.getType());
		original.getAttributes().getAsMap().forEach(copy.getAttributes()::putAttribute);
		vehicles.addVehicle(copy);
		clonedVehicles++;
		return copy.getId();
	}

	/** Shifts all times of the plan; times never become negative. */
	static void shift(Plan plan, double shift_s) {
		for (PlanElement element : plan.getPlanElements()) {
			if (element instanceof Activity activity) {
				activity.getStartTime().ifDefined(t -> activity.setStartTime(Math.max(0.0, t + shift_s)));
				activity.getEndTime().ifDefined(t -> activity.setEndTime(Math.max(0.0, t + shift_s)));
			} else if (element instanceof Leg leg) {
				leg.getDepartureTime().ifDefined(t -> leg.setDepartureTime(Math.max(0.0, t + shift_s)));
			}
		}
	}

	/** Plans removed by {@link #keepOnlySelectedPlans} in the last run. */
	public int getRemovedPlans() {
		return removedPlans;
	}

	public int getClonedPersons() {
		return clonedPersons;
	}

	public int getClonedHouseholds() {
		return clonedHouseholds;
	}

	public int getClonedVehicles() {
		return clonedVehicles;
	}
}

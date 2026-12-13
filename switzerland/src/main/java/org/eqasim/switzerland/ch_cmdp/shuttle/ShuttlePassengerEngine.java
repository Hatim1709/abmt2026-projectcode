package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Identifiable;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.events.PersonEntersVehicleEvent;
import org.matsim.api.core.v01.events.PersonLeavesVehicleEvent;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.Route;
import org.matsim.contrib.drt.optimizer.constraints.DrtRouteConstraints;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.load.DvrpLoad;
import org.matsim.contrib.dvrp.load.DvrpLoadType;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.optimizer.VrpOptimizer;
import org.matsim.contrib.dvrp.passenger.AdvanceRequestProvider;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerEngine;
import org.matsim.contrib.dvrp.passenger.PassengerGroupIdentifier;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickupActivity;
import org.matsim.contrib.dvrp.passenger.PassengerRequest;
import org.matsim.contrib.dvrp.passenger.PassengerRequestCreator;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerRequestValidator;
import org.matsim.contrib.dvrp.passenger.PassengerWaitingEvent;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeQSimModule;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.mobsim.framework.MobsimAgent;
import org.matsim.core.mobsim.framework.MobsimDriverAgent;
import org.matsim.core.mobsim.framework.MobsimPassengerAgent;
import org.matsim.core.mobsim.framework.MobsimTimer;
import org.matsim.core.mobsim.framework.PlanAgent;
import org.matsim.core.mobsim.qsim.InternalInterface;
import org.matsim.core.mobsim.qsim.agents.HasModifiablePlan;
import org.matsim.core.mobsim.qsim.agents.WithinDayAgentUtils;
import org.matsim.core.mobsim.qsim.interfaces.MobsimVehicle;
import org.matsim.core.modal.ModalProviders;
import org.matsim.core.router.TripRouter;
import org.matsim.core.router.TripStructureUtils;

import com.google.common.base.Preconditions;
import com.google.common.base.Verify;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

/**
 * Passenger engine of the shuttle modes: MATSim's {@code DefaultPassengerEngine} (DVRP 2026.0-2025w33, together with
 * its package-private {@code InternalPassengerHandling}), copied because the original is final and has no hook for
 * rejections. Two changes:
 * <ul>
 * <li>A rejected request no longer aborts the traveller for the rest of the day; the rest of the trip becomes a
 * substitute trip ({@link ShuttleSubstituteTrip}, decisions 1b and 1c of 12 December). Only if no substitute route is
 * found is the traveller aborted as before. Every outcome is counted in {@link ShuttleSubstitutes}.</li>
 * <li>The request's time window counts from the actual request, not from the planned departure
 * ({@link #windowFromRequest}, 13 December).</li>
 * </ul>
 *
 * <p>Prebooking and group departures are kept as in the original, although the shuttle uses neither.
 */
public final class ShuttlePassengerEngine implements PassengerEngine, PassengerRequestRejectedEventHandler {
	private static final Logger logger = LogManager.getLogger(ShuttlePassengerEngine.class);

	private final String mode;
	private final Set<String> departureModes;

	private final MobsimTimer mobsimTimer;
	private final EventsManager eventsManager;

	private final PassengerRequestCreator requestCreator;
	private final VrpOptimizer optimizer;
	private final Network network;
	private final PassengerRequestValidator requestValidator;

	private final AdvanceRequestProvider advanceRequestProvider;
	private final AtomicInteger currentRequestId = new AtomicInteger(-1);

	private final ShuttleSubstituteTrip substituteTrip;
	private final ShuttleSubstitutes substitutes;

	private InternalInterface internalInterface;

	// accessed in doSimStep() and handleDeparture() (no need to sync)
	private final Map<Id<Request>, List<MobsimPassengerAgent>> activePassengers = new HashMap<>();

	// holds vehicle stop activities for requests that have not arrived at departure point yet
	private final Map<Id<Request>, PassengerPickupActivity> waitingForPassenger = new HashMap<>();

	// accessed in doSimStep() and handleEvent() (potential data races)
	private final Queue<PassengerRequestRejectedEvent> rejectedRequestsEvents = new ConcurrentLinkedQueue<>();

	private final PassengerGroupIdentifier passengerGroupIdentifier;
	private final DvrpLoadType loadType;
	private final Map<Id<PassengerGroupIdentifier.PassengerGroup>, List<MobsimPassengerAgent>> groupDepartureStage = new LinkedHashMap<>();

	ShuttlePassengerEngine(String mode, Set<String> departureModes, EventsManager eventsManager,
			MobsimTimer mobsimTimer, PassengerRequestCreator requestCreator, VrpOptimizer optimizer, Network network,
			PassengerRequestValidator requestValidator, AdvanceRequestProvider advanceRequestProvider,
			PassengerGroupIdentifier passengerGroupIdentifier, ShuttleSubstituteTrip substituteTrip,
			ShuttleSubstitutes substitutes, DvrpLoadType loadType) {
		this.mode = mode;
		this.departureModes = departureModes;
		this.mobsimTimer = mobsimTimer;
		this.requestCreator = requestCreator;
		this.optimizer = optimizer;
		this.network = network;
		this.requestValidator = requestValidator;
		this.eventsManager = eventsManager;
		this.advanceRequestProvider = advanceRequestProvider;
		this.passengerGroupIdentifier = passengerGroupIdentifier;
		this.substituteTrip = substituteTrip;
		this.substitutes = substitutes;
		this.loadType = loadType;
	}

	@Override
	public void setInternalInterface(InternalInterface internalInterface) {
		this.internalInterface = internalInterface;
	}

	@Override
	public void onPrepareSim() {
	}

	@Override
	public void doSimStep(double time) {
		handleGroupDepartures(time);

		// If prebooked requests are rejected (by the optimizer, through an event) after submission, but before
		// departure, the PassengerEngine does not know this agent yet. Hence, we wait with handling the rejection
		// until the agent has arrived here (if ever).
		Iterator<PassengerRequestRejectedEvent> iterator = rejectedRequestsEvents.iterator();

		while (iterator.hasNext()) {
			PassengerRequestRejectedEvent event = iterator.next();
			if (event.getTime() == time) {
				// There is a potential race condition wrt processing rejection events between doSimStep() and
				// handleEvent(). To ensure a deterministic behaviour, we only process events from the previous time
				// step.
				break;
			}

			List<MobsimPassengerAgent> passengers = activePassengers.remove(event.getRequestId());

			if (passengers != null) {
				// Changed from the original: a substitute trip instead of the abort, see the class comment
				for (MobsimPassengerAgent passenger : passengers) {
					handleRejectedPassenger(passenger, mobsimTimer.getTimeOfDay());
					internalInterface.arrangeNextAgentState(passenger);
				}
				iterator.remove();
			}
		}
	}

	/** Puts the traveller on a substitute trip, or aborts it as before if there is no route. */
	private void handleRejectedPassenger(MobsimPassengerAgent passenger, double now) {
		String tripMode = mode;
		try {
			if (passenger instanceof HasModifiablePlan) {
				Plan plan = WithinDayAgentUtils.getModifiablePlan(passenger);
				int legIndex = WithinDayAgentUtils.getCurrentPlanElementIndex(passenger);
				Leg leg = (Leg) plan.getPlanElements().get(legIndex);
				String routingMode = TripStructureUtils.getRoutingMode(leg);
				tripMode = routingMode != null ? routingMode : leg.getMode();
				Id<Link> linkId = passenger.getCurrentLinkId();

				ShuttleSubstituteTrip.Kind kind = substituteTrip.replace(plan, legIndex, linkId, now);
				if (kind != null) {
					internalInterface.unregisterAdditionalAgentOnLink(passenger.getId(), linkId);
					WithinDayAgentUtils.resetCaches(passenger);
					passenger.notifyArrivalOnLinkByNonNetworkMode(linkId);
					passenger.endLegAndComputeNextState(now);
					substitutes.record(mode, tripMode, kind.label());
					return;
				}
			}
		} catch (RuntimeException e) {
			logger.warn("Substitute trip for a rejected " + mode + " request failed, traveller aborted as before ("
					+ e + ")");
		}

		substitutes.record(mode, tripMode, ShuttleSubstitutes.ABORTED);
		passenger.setStateToAbort(now);
	}

	/**
	 * The service promise counts from the request (decision 5 of 11 December: pick-up within the maximum wait,
	 * delivery within 1.5 × direct ride + 10 min "after booking"). DRT 2025w33 instead copies the absolute
	 * {@code latestStartTime} and {@code latestArrivalTime} that were computed when the leg was routed, for its
	 * planned departure ({@code DrtRequestCreator}). A traveller who reaches the shuttle later than planned, e.g.
	 * after a full bus on the way to a shuttle + train trip, then finds a window that has already closed and is
	 * rejected by any fleet; one who arrives early gets a longer window. First combined batches, 12 December: every
	 * rejection that no fleet removed had its latest pick-up 20 min to 2.8 h before the request.
	 *
	 * <p>Returns a copy of the route with the whole window shifted to the actual request time; the plan's own route is
	 * not changed. Routes without a finite planned departure are returned as they are.
	 */
	static Route windowFromRequest(Route route, double now, DvrpLoadType loadType) {
		if (!(route instanceof DrtRoute drtRoute)) {
			return route;
		}
		DrtRouteConstraints c = drtRoute.getConstraints();
		if (c == null || !Double.isFinite(c.earliestStartTime())) {
			return route;
		}
		double shift = now - c.earliestStartTime();
		if (shift == 0.0) {
			return route;
		}
		// A new route with the fields the request creator reads (distance, direct ride, load, window). Not clone():
		// it is shallow, both routes would share one description and setConstraints would change the plan's route.
		// Not the serialised description either: DRT 2025w33 writes a maxWaitTime field that it cannot read back.
		DrtRoute copy = new DrtRoute(drtRoute.getStartLinkId(), drtRoute.getEndLinkId());
		copy.setDistance(drtRoute.getDistance());
		copy.setDirectRideTime(drtRoute.getDirectRideTime());
		DvrpLoad load = drtRoute.getLoad(loadType);
		if (load != null) {
			copy.setLoad(load, loadType);
		}
		copy.setConstraints(new DrtRouteConstraints(c.earliestStartTime() + shift, c.latestStartTime() + shift,
				c.latestArrivalTime() + shift, c.maxRideDuration(), c.maxPickupDelay(), c.lateDiversionThreshold(),
				c.allowRejection()));
		return copy;
	}

	private void handleGroupDepartures(double now) {
		groupDepartureStage.values().forEach(g -> g.sort(Comparator.comparing(Identifiable::getId)));
		for (List<MobsimPassengerAgent> group : groupDepartureStage.values()) {
			handleDepartureImpl(now, group);
		}
		groupDepartureStage.clear();
	}

	private void handleDepartureImpl(double now, List<MobsimPassengerAgent> group) {
		List<Id<Person>> groupIds = group.stream().map(Identifiable::getId).toList();

		List<Route> routes = group.stream().map(agent -> {
			Leg leg = (Leg) ((PlanAgent) agent).getCurrentPlanElement();
			return leg.getRoute();
		}).toList();

		MobsimPassengerAgent representative = group.getFirst();

		Id<Link> fromLinkId = representative.getCurrentLinkId();
		Id<Link> toLinkId = representative.getDestinationLinkId();

		Preconditions.checkArgument(group.stream().allMatch(a -> a.getCurrentLinkId().equals(fromLinkId)));
		Preconditions.checkArgument(group.stream().allMatch(a -> a.getDestinationLinkId().equals(toLinkId)));

		// try to find a prebooked requests that is associated to this leg
		Leg leg = (Leg) ((PlanAgent) representative).getCurrentPlanElement();
		PassengerRequest request = advanceRequestProvider.retrieveRequest(representative, leg);

		if (request == null) { // immediate request
			// Changed from the original: the time window counts from the actual request, see windowFromRequest
			List<Route> requestRoutes = routes.stream().map(route -> windowFromRequest(route, now, loadType)).toList();
			request = requestCreator.createRequest(createRequestId(), groupIds, requestRoutes, getLink(fromLinkId),
					getLink(toLinkId), now, now);

			// must come before validateAndSubmitRequest (to come before rejection event)
			eventsManager.processEvent(new PassengerWaitingEvent(now, mode, request.getId(), groupIds));
			activePassengers.put(request.getId(), group);

			validateAndSubmitRequest(group, request, now);
		} else { // advance request
			Preconditions.checkArgument(request.getPassengerIds().size() == group.size());
			Preconditions.checkArgument(request.getPassengerIds().containsAll(groupIds));

			for (MobsimPassengerAgent agent : group) {
				eventsManager.processEvent(new PassengerWaitingEvent(now, mode, request.getId(), List.of(agent.getId())));
			}

			activePassengers.put(request.getId(), group);

			PassengerPickupActivity pickupActivity = waitingForPassenger.remove(request.getId());
			if (pickupActivity != null) {
				// the vehicle is already waiting for the request, notify it
				pickupActivity.notifyPassengersAreReadyForDeparture(group, now);
			}
		}
	}

	@Override
	public void afterSim() {
	}

	@Override
	public boolean handleDeparture(double now, MobsimAgent agent, Id<Link> fromLinkId) {
		if (!departureModes.contains(agent.getMode())) {
			return false;
		}

		MobsimPassengerAgent passenger = (MobsimPassengerAgent) agent;
		internalInterface.registerAdditionalAgentOnLink(passenger);

		Optional<Id<PassengerGroupIdentifier.PassengerGroup>> groupId = passengerGroupIdentifier.getGroupId(passenger);

		if (groupId.isPresent()) {
			groupDepartureStage.computeIfAbsent(groupId.get(), k -> new ArrayList<>()).add(passenger);
			// terminate early as more group members may depart later
			return true;
		}

		handleDepartureImpl(now, List.of(passenger));

		return true;
	}

	private void validateAndSubmitRequest(List<MobsimPassengerAgent> passengers, PassengerRequest request, double now) {
		activePassengers.put(request.getId(), passengers);
		if (validateRequest(request, now)) {
			// need to synchronise to address cases where requestSubmitted() may:
			// - be called from outside DepartureHandlers
			// - interfere with VrpOptimizer.nextTask()
			// - impact VrpAgentLogic.computeNextAction()
			synchronized (optimizer) {
				// optimizer can also reject request if cannot handle it
				// (async operation, notification comes via the events channel)
				optimizer.requestSubmitted(request);
			}
		}
	}

	private Link getLink(Id<Link> linkId) {
		return Preconditions.checkNotNull(network.getLinks().get(linkId),
				"Link id=%s does not exist in network for mode %s. Agent departs from a link that does not belong to that network?",
				linkId, mode);
	}

	@Override
	public boolean notifyWaitForPassengers(PassengerPickupActivity pickupActivity, MobsimDriverAgent driver,
			Id<Request> requestId) {
		if (!activePassengers.containsKey(requestId)) {
			waitingForPassenger.put(requestId, pickupActivity);
			return false;
		}

		return true;
	}

	@Override
	public boolean tryPickUpPassengers(PassengerPickupActivity pickupActivity, MobsimDriverAgent driver,
			Id<Request> requestId, double now) {
		boolean pickedUp = tryPickUpPassengers(driver, activePassengers.get(requestId), requestId, now);
		Verify.verify(pickedUp, "Not possible without prebooking");
		return pickedUp;
	}

	@Override
	public void dropOffPassengers(MobsimDriverAgent driver, Id<Request> requestId, double now) {
		dropOffPassengers(driver, activePassengers.remove(requestId), requestId, now);
	}

	@Override
	public void handleEvent(PassengerRequestRejectedEvent event) {
		if (event.getMode().equals(mode)) {
			rejectedRequestsEvents.add(event);
		}
	}

	// From InternalPassengerHandling (package-private in DVRP)

	private Id<Request> createRequestId() {
		return Id.create(mode + "_" + currentRequestId.incrementAndGet(), Request.class);
	}

	private boolean validateRequest(PassengerRequest request, double now) {
		Set<String> violations = requestValidator.validateRequest(request);
		if (!violations.isEmpty()) {
			String cause = String.join(", ", violations);
			logger.warn(String.format("Request: %s of mode: %s will not be served. Cause: %s", request.getId(), mode,
					cause));
			eventsManager.processEvent(
					new PassengerRequestRejectedEvent(now, mode, request.getId(), request.getPassengerIds(), cause));
		}
		return violations.isEmpty();
	}

	private boolean tryPickUpPassengers(MobsimDriverAgent driver, List<MobsimPassengerAgent> passengers,
			Id<Request> requestId, double now) {
		// ensure for every passenger first
		for (MobsimPassengerAgent passenger : passengers) {
			if (internalInterface.unregisterAdditionalAgentOnLink(passenger.getId(), driver.getCurrentLinkId()) == null) {
				// only possible with prebooking
				return false;
			}
		}

		for (MobsimPassengerAgent passenger : passengers) {
			MobsimVehicle mobVehicle = driver.getVehicle();
			mobVehicle.addPassenger(passenger);
			passenger.setVehicle(mobVehicle);

			Id<DvrpVehicle> vehicleId = Id.create(mobVehicle.getId(), DvrpVehicle.class);
			eventsManager.processEvent(new PersonEntersVehicleEvent(now, passenger.getId(), mobVehicle.getId()));
			eventsManager.processEvent(new PassengerPickedUpEvent(now, mode, requestId, passenger.getId(), vehicleId));
		}

		return true;
	}

	private void dropOffPassengers(MobsimDriverAgent driver, List<MobsimPassengerAgent> passengers,
			Id<Request> requestId, double now) {
		MobsimVehicle mobVehicle = driver.getVehicle();
		Id<DvrpVehicle> vehicleId = Id.create(mobVehicle.getId(), DvrpVehicle.class);

		for (MobsimPassengerAgent passenger : passengers) {
			mobVehicle.removePassenger(passenger);
			passenger.setVehicle(null);

			eventsManager.processEvent(new PassengerDroppedOffEvent(now, mode, requestId, passenger.getId(), vehicleId));
			eventsManager.processEvent(new PersonLeavesVehicleEvent(now, passenger.getId(), mobVehicle.getId()));

			passenger.notifyArrivalOnLinkByNonNetworkMode(passenger.getDestinationLinkId());
			passenger.endLegAndComputeNextState(now);
			internalInterface.arrangeNextAgentState(passenger);
		}
	}

	public static Provider<PassengerEngine> createProvider(String mode) {
		return new ModalProviders.AbstractProvider<>(mode, DvrpModes::mode) {
			@Inject
			private EventsManager eventsManager;

			@Inject
			private MobsimTimer mobsimTimer;

			@Inject
			private TripRouter tripRouter;

			@Inject
			private Scenario scenario;

			@Inject
			private ShuttleSubstitutes substitutes;

			@Override
			public ShuttlePassengerEngine get() {
				ShuttleSubstituteTrip substituteTrip = new ShuttleSubstituteTrip(tripRouter, scenario.getNetwork(),
						scenario.getActivityFacilities());
				return new ShuttlePassengerEngine(getMode(), Collections.singleton(getMode()), eventsManager,
						mobsimTimer, getModalInstance(PassengerRequestCreator.class),
						getModalInstance(VrpOptimizer.class), getModalInstance(Network.class),
						getModalInstance(PassengerRequestValidator.class),
						getModalInstance(AdvanceRequestProvider.class),
						getModalInstance(PassengerGroupIdentifier.class), substituteTrip, substitutes,
						getModalInstance(DvrpLoadType.class));
			}
		};
	}

	/**
	 * Replaces DVRP's default passenger engine of one shuttle mode by this one; installed as an overriding QSim
	 * module, so the rest of DRT's QSim setup stays as it is.
	 */
	public static class QSimModule extends AbstractDvrpModeQSimModule {
		public QSimModule(String mode) {
			super(mode);
		}

		@Override
		protected void configureQSim() {
			bindModal(PassengerEngine.class).toProvider(createProvider(getMode())).asEagerSingleton();
		}
	}
}

package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.ArrayList;
import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Route;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.router.StageActivityTypeIdentifier;
import org.matsim.core.router.TripRouter;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.facilities.ActivityFacilities;
import org.matsim.facilities.FacilitiesUtils;
import org.matsim.facilities.Facility;
import org.matsim.pt.routes.TransitPassengerRoute;
import org.matsim.utils.objectattributes.attributable.Attributes;
import org.matsim.utils.objectattributes.attributable.AttributesImpl;

/**
 * Substitute for a rejected shuttle request (decisions 1b and 1c of 12 December): instead of losing the rest of the
 * day, the traveller goes on from the pickup stop. The rest of the trip is routed again, from the pickup stop to the
 * trip's destination and at the time of the rejection, with the model's public transport router, which walks where no
 * connection is better. A traveller turned away by the shuttle is thus treated like any other public transport user;
 * nothing is invented.
 *
 * <p>The plan changed here is the agent's own copy for this mobsim (see {@code WithinDayAgentUtils.getModifiablePlan}),
 * so the stored plan that mode choice sees in the next iteration keeps its shuttle trip.
 *
 * <p>Shape of the trip afterwards: the rejected shuttle leg ends where it started (a leg of length zero that lasted
 * from the request to the rejection), followed by a "&lt;shuttle mode&gt; interaction" stage activity at the stop and
 * the new legs to the destination. All legs keep the trip's routing mode, so the outputs still count the trip as the
 * shuttle trip that was chosen; the rejection event and the zero-length shuttle leg mark it as a substitute.
 */
public class ShuttleSubstituteTrip {
	private static final Logger logger = LogManager.getLogger(ShuttleSubstituteTrip.class);

	/** What replaced the rejected shuttle part. */
	public enum Kind {
		/** a route with at least one public transport leg */
		PT,
		/** walking only (no connection better than walking, or the public transport router failed) */
		WALK;

		public String label() {
			return name().toLowerCase();
		}
	}

	private final TripRouter tripRouter;
	private final Network network;
	private final ActivityFacilities facilities;

	public ShuttleSubstituteTrip(TripRouter tripRouter, Network network, ActivityFacilities facilities) {
		this.tripRouter = tripRouter;
		this.network = network;
		this.facilities = facilities;
	}

	/**
	 * Replaces, in the given plan, the rest of the trip from the rejected shuttle leg on.
	 *
	 * @param plan     the agent's modifiable plan copy
	 * @param legIndex index of the rejected shuttle leg in the plan
	 * @param linkId   link of the pickup stop, where the traveller waits
	 * @param now      time of the rejection
	 * @return the kind of substitute, or null if no route was found; the plan is then unchanged
	 */
	public Kind replace(Plan plan, int legIndex, Id<Link> linkId, double now) {
		List<PlanElement> elements = plan.getPlanElements();
		Leg rejectedLeg = (Leg) elements.get(legIndex);
		String routingMode = TripStructureUtils.getRoutingMode(rejectedLeg);
		if (routingMode == null) {
			routingMode = rejectedLeg.getMode();
		}

		int destinationIndex = destinationIndex(elements, legIndex);
		Activity destination = (Activity) elements.get(destinationIndex);

		Link link = network.getLinks().get(linkId);
		Coord coord = stopCoord(elements, legIndex, link);
		Facility from = FacilitiesUtils.wrapLinkAndCoord(link, coord);
		Facility to = FacilitiesUtils.toFacility(destination, facilities);
		Person person = plan.getPerson();
		Attributes tripAttributes = tripAttributes(plan, rejectedLeg);

		List<? extends PlanElement> route = route(TransportMode.pt, from, to, now, person, tripAttributes);
		if (route == null) {
			route = route(TransportMode.walk, from, to, now, person, tripAttributes);
		}
		if (route == null) {
			return null;
		}

		// The rejected leg ends where it started; it lasted from the request to the rejection
		Route zeroRoute = RouteUtils.createGenericRouteImpl(linkId, linkId);
		zeroRoute.setDistance(0.0);
		double travelTime = rejectedLeg.getDepartureTime().isDefined()
				? Math.max(0.0, now - rejectedLeg.getDepartureTime().seconds())
				: 0.0;
		zeroRoute.setTravelTime(travelTime);
		rejectedLeg.setRoute(zeroRoute);
		rejectedLeg.setTravelTime(travelTime);

		// Rest of the old trip out, stage activity at the stop and the new legs in. Stage activities as standard
		// activities: the agent's plan copy has only those, and the mobsim sets their start times, which MATSim's
		// lightweight interaction activities refuse.
		List<PlanElement> inserted = new ArrayList<>();
		inserted.add(standardStage(
				PopulationUtils.createStageActivityFromCoordLinkIdAndModePrefix(coord, linkId, rejectedLeg.getMode())));

		Kind kind = Kind.WALK;
		for (PlanElement element : route) {
			if (element instanceof Leg leg) {
				TripStructureUtils.setRoutingMode(leg, routingMode);
				if (leg.getRoute() instanceof TransitPassengerRoute || TransportMode.pt.equals(leg.getMode())) {
					kind = Kind.PT;
				}
				inserted.add(leg);
			} else {
				inserted.add(standardStage((Activity) element));
			}
		}

		elements.subList(legIndex + 1, destinationIndex).clear();
		elements.addAll(legIndex + 1, inserted);

		return kind;
	}

	private List<? extends PlanElement> route(String mode, Facility from, Facility to, double now, Person person,
			Attributes tripAttributes) {
		try {
			List<? extends PlanElement> route = tripRouter.calcRoute(mode, from, to, now, person, tripAttributes);
			if (route == null || route.isEmpty() || !(route.get(0) instanceof Leg)
					|| !(route.get(route.size() - 1) instanceof Leg)) {
				return null;
			}
			return route;
		} catch (RuntimeException e) {
			logger.warn("Substitute trip: routing with mode " + mode + " failed (" + e + ")");
			return null;
		}
	}

	/** A stage activity as a standard activity of zero duration. */
	private static Activity standardStage(Activity activity) {
		Activity standard = PopulationUtils.convertInteractionToStandardActivity(activity);
		if (StageActivityTypeIdentifier.isStageActivity(standard.getType())) {
			standard.setMaximumDuration(0.0);
		}
		return standard;
	}

	/** The trip's destination: the first activity after the leg that is not a stage activity. */
	static int destinationIndex(List<PlanElement> elements, int legIndex) {
		for (int i = legIndex + 1; i < elements.size(); i++) {
			if (elements.get(i) instanceof Activity activity && !StageActivityTypeIdentifier.isStageActivity(activity.getType())) {
				return i;
			}
		}
		throw new IllegalStateException("No destination activity after plan element " + legIndex);
	}

	/** Coordinate of the stop: of the activity before the leg if it is on the same link, else of the link. */
	private static Coord stopCoord(List<PlanElement> elements, int legIndex, Link link) {
		if (legIndex > 0 && elements.get(legIndex - 1) instanceof Activity before && before.getCoord() != null
				&& link.getId().equals(before.getLinkId())) {
			return before.getCoord();
		}
		return link.getCoord();
	}

	private static Attributes tripAttributes(Plan plan, Leg leg) {
		try {
			TripStructureUtils.Trip trip = TripStructureUtils.findTripAtPlanElement(leg, plan);
			if (trip != null && trip.getTripAttributes() != null) {
				return trip.getTripAttributes();
			}
		} catch (RuntimeException e) {
			// no trip attributes: route without them
		}
		return new AttributesImpl();
	}
}

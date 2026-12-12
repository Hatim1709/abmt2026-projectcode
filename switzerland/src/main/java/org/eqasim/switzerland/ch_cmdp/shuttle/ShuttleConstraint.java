package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.Collection;
import java.util.List;

import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Route;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.contribs.discrete_mode_choice.model.constraints.AbstractTripConstraint;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.TripConstraint;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.TripConstraintFactory;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.candidates.RoutedTripCandidate;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.candidates.TripCandidate;

import com.google.inject.Inject;

/**
 * Which trips may use a shuttle, for each service with its own stops and settings.
 *
 * <p>Before routing (cheap, avoids routing trips that cannot work):
 * <ul>
 * <li>shuttle-only: origin and destination both within walking distance of a stop of that service;</li>
 * <li>feeder: origin or destination within walking distance of a stop of that service (the other end is reached
 * by public transport).</li>
 * </ul>
 *
 * <p>After routing, the hub rule ("many to few", if switched on for the service): a shuttle-only trip must board
 * or alight at a hub. Feeder trips always do, because their shuttle part ends or starts at a railway station.
 *
 * <p>Trips whose route contains no shuttle leg at all (the router found walking better) are removed by eqasim's
 * DrtWalkConstraint (shuttle-only) and FeederConstraint (feeder), which the config also lists. Service hours are
 * checked by eqasim's LegTimeConstraint, for shuttle-only and feeder trips alike.
 *
 * <p>After estimation, shuttle and feeder options whose utility was not a valid number are removed (marked by
 * {@link ShuttleDiagnostics#INVALID_UTILITY}).
 */
public class ShuttleConstraint extends AbstractTripConstraint {
	public static final String NAME = "ShuttleConstraint";

	private final ShuttleServices services;

	public ShuttleConstraint(ShuttleServices services) {
		this.services = services;
	}

	@Override
	public boolean validateBeforeEstimation(DiscreteModeChoiceTrip trip, String mode, List<String> previousModes) {
		ShuttleServices.Service service = services.byDrtMode(mode);
		if (service != null) {
			return service.stops().isWithinWalkingDistance(trip.getOriginActivity().getCoord())
					&& service.stops().isWithinWalkingDistance(trip.getDestinationActivity().getCoord());
		}

		service = services.byFeederMode(mode);
		if (service != null) {
			return service.stops().isWithinWalkingDistance(trip.getOriginActivity().getCoord())
					|| service.stops().isWithinWalkingDistance(trip.getDestinationActivity().getCoord());
		}

		return true;
	}

	@Override
	public boolean validateAfterEstimation(DiscreteModeChoiceTrip trip, TripCandidate candidate,
			List<TripCandidate> previousCandidates) {
		ShuttleServices.Service service = services.byAnyMode(candidate.getMode());
		if (service == null) {
			return true;
		}

		if (ShuttleDiagnostics.isInvalid(candidate.getUtility())) {
			return false;
		}

		if (service.config().useHubRule && candidate.getMode().equals(service.config().mode)
				&& candidate instanceof RoutedTripCandidate routed) {
			for (PlanElement element : routed.getRoutedPlanElements()) {
				if (element instanceof Leg leg && leg.getMode().equals(service.config().mode)) {
					Route route = leg.getRoute();
					return service.stops().isHubLink(route.getStartLinkId())
							|| service.stops().isHubLink(route.getEndLinkId());
				}
			}
		}

		return true;
	}

	public static class Factory implements TripConstraintFactory {
		private final ShuttleServices services;

		@Inject
		public Factory(ShuttleServices services) {
			this.services = services;
		}

		@Override
		public TripConstraint createConstraint(Person person, List<DiscreteModeChoiceTrip> planTrips,
				Collection<String> availableModes) {
			return new ShuttleConstraint(services);
		}
	}
}

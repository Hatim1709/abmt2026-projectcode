package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.Collection;
import java.util.List;

import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.contribs.discrete_mode_choice.model.constraints.AbstractTripConstraint;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.TripConstraint;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.TripConstraintFactory;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.candidates.RoutedTripCandidate;
import org.matsim.contribs.discrete_mode_choice.model.trip_based.candidates.TripCandidate;
import org.matsim.pt.routes.TransitPassengerRoute;

import com.google.inject.Inject;

/**
 * The waiting rule (see {@link WaitRuleConfigGroup}) as a trip constraint: after routing, a candidate whose public
 * transport legs wait longer than the limits is removed. Ported from Nelli's Le Locle code (first wait only) and
 * extended to transfer waits.
 *
 * <ul>
 * <li>First wait: boarding time of the first public transport vehicle minus the start of its leg. If a shuttle is
 * the first vehicle, its own promise bounds the wait and the first train counts as a transfer.</li>
 * <li>Transfer waits: the same for every later public transport leg (after a walk between platforms or after a
 * shuttle ride).</li>
 * <li>Trips from or to "outside" and "border" activities are not checked: they keep their initial mode (eqasim's
 * outside and border constraints), and removing it would leave no choice.</li>
 * </ul>
 */
public class WaitRuleConstraint extends AbstractTripConstraint {
	public static final String NAME = "WaitRuleConstraint";

	private final double maxFirstWait_s;
	private final double maxTransferWait_s;

	public WaitRuleConstraint(double maxFirstWait_s, double maxTransferWait_s) {
		this.maxFirstWait_s = maxFirstWait_s;
		this.maxTransferWait_s = maxTransferWait_s;
	}

	static boolean fixedMode(Activity activity) {
		return "outside".equals(activity.getType()) || "border".equals(activity.getType());
	}

	@Override
	public boolean validateAfterEstimation(DiscreteModeChoiceTrip trip, TripCandidate candidate,
			List<TripCandidate> previousCandidates) {
		if (!(candidate instanceof RoutedTripCandidate routed)) {
			return true;
		}

		if (fixedMode(trip.getOriginActivity()) || fixedMode(trip.getDestinationActivity())) {
			return true;
		}

		return isAllowed(routed.getRoutedPlanElements(), maxFirstWait_s, maxTransferWait_s);
	}

	/** Whether the waits of these plan elements respect the limits (a limit of 0 or less is not checked). */
	static boolean isAllowed(List<? extends PlanElement> elements, double maxFirstWait_s, double maxTransferWait_s) {
		boolean firstVehicle = true;

		for (PlanElement element : elements) {
			if (!(element instanceof Leg leg)) {
				continue;
			}

			if (leg.getRoute() instanceof DrtRoute) {
				firstVehicle = false; // the shuttle's promise bounds its own wait
				continue;
			}

			if (TransportMode.pt.equals(leg.getMode()) && leg.getRoute() instanceof TransitPassengerRoute route) {
				if (!route.getBoardingTime().isDefined() || !leg.getDepartureTime().isDefined()) {
					firstVehicle = false;
					continue;
				}

				double wait_s = Math.max(0.0, route.getBoardingTime().seconds() - leg.getDepartureTime().seconds());
				double limit_s = firstVehicle ? maxFirstWait_s : maxTransferWait_s;

				if (limit_s > 0.0 && wait_s > limit_s) {
					return false;
				}

				firstVehicle = false;
			}
		}

		return true;
	}

	public static class Factory implements TripConstraintFactory {
		private final double maxFirstWait_s;
		private final double maxTransferWait_s;

		@Inject
		public Factory(WaitRuleConfigGroup config) {
			if (!(config.maxFirstWait_min > 0.0)) {
				throw new IllegalArgumentException("The waiting rule needs a positive first-wait limit");
			}
			this.maxFirstWait_s = config.maxFirstWait_min * 60.0;
			this.maxTransferWait_s = config.maxTransferWait_min * 60.0;
		}

		@Override
		public TripConstraint createConstraint(Person person, List<DiscreteModeChoiceTrip> planTrips,
				Collection<String> availableModes) {
			return new WaitRuleConstraint(maxFirstWait_s, maxTransferWait_s);
		}
	}
}

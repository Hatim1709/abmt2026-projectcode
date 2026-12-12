package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.List;

import org.eqasim.core.simulation.mode_choice.utilities.predictors.PredictorUtils;
import org.eqasim.core.simulation.mode_choice.utilities.variables.PtVariables;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.core.router.TripStructureUtils;

import com.google.inject.Inject;

/**
 * Times and cost of a shuttle trip (or of the shuttle part of a feeder trip) as the mode choice sees them, in
 * the variables of the public transport model: in-vehicle time, waiting time, walking time, no transfers. Works for
 * every service; each uses its own {@link ShuttleServiceConfigGroup#delayShare}.
 *
 * <p>When the mode choice evaluates a shuttle trip, the trip has not happened yet: the router only knows the
 * direct ride time and the service promise. The promise lets a trip arrive at most maxTravelTime after the
 * request (alpha x direct ride + beta, waiting included) and wait at most maxWaitTime. We expect a share
 * delayShare of the slack (maxTravelTime minus direct ride) to be used: first as waiting, up to the maximum wait,
 * the rest as detour in the vehicle. eqasim's default DRT predictor instead takes the worst case of both, which
 * counts the waiting twice.
 *
 * <p>delayShare should be checked against the waits and detours observed in a run and adjusted.
 */
public class ShuttlePredictor {
	private final ShuttleServices services;
	private final ShuttleCostModel costModel;

	@Inject
	public ShuttlePredictor(ShuttleServices services, ShuttleCostModel costModel) {
		this.services = services;
		this.costModel = costModel;
	}

	public PtVariables predictVariables(Person person, DiscreteModeChoiceTrip trip,
			List<? extends PlanElement> elements) {
		double inVehicleTime_min = 0.0;
		double waitingTime_min = 0.0;
		double accessEgressTime_min = 0.0;

		for (Leg leg : TripStructureUtils.getLegs(elements)) {
			ShuttleServices.Service service = services.byDrtMode(leg.getMode());

			if (service != null) {
				DrtRoute route = (DrtRoute) leg.getRoute();
				double[] waitAndRide = expectedWaitAndRide(route.getDirectRideTime(), route.getMaxTravelTime(),
						route.getConstraints().getMaxWaitTime(), service.config().delayShare);
				waitingTime_min += waitAndRide[0] / 60.0;
				inVehicleTime_min += waitAndRide[1] / 60.0;
			} else if (leg.getMode().equals(TransportMode.walk) || leg.getMode().equals(TransportMode.non_network_walk)) {
				accessEgressTime_min += leg.getTravelTime().seconds() / 60.0;
			} else {
				throw new IllegalStateException("Unexpected leg mode in a shuttle trip: " + leg.getMode());
			}
		}

		double cost_CHF = costModel.calculateCost_MU(person, trip, elements);
		double euclideanDistance_km = PredictorUtils.calculateEuclideanDistance_km(trip);

		return new PtVariables(inVehicleTime_min, waitingTime_min, accessEgressTime_min, 0, cost_CHF,
				euclideanDistance_km);
	}

	/**
	 * Expected waiting and riding time in seconds, see the class description.
	 *
	 * @return {waiting time, in-vehicle time}
	 */
	static double[] expectedWaitAndRide(double directRide_s, double maxTravelTime_s, double maxWait_s,
			double delayShare) {
		double delay = delayShare * Math.max(0.0, maxTravelTime_s - directRide_s);
		double wait = Math.min(maxWait_s, delay);
		return new double[] { wait, directRide_s + delay - wait };
	}
}

package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.List;

import org.eqasim.core.simulation.mode_choice.cost.AbstractCostModel;
import org.eqasim.switzerland.ch_cmdp.mode_choice.parameters.SwissCostParameters;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.predictors.SwissPersonPredictor;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.variables.SwissPersonVariables;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.core.utils.geometry.CoordUtils;

import com.google.inject.Inject;

/**
 * Fare of a shuttle ride (design decision: the shuttle is part of the normal public transport ticket).
 *
 * <ul>
 * <li>Shuttle part of a feeder trip: nothing extra, the public transport ticket of the train part covers it
 * (that part is priced by SwissPtCostModel).</li>
 * <li>Shuttle-only trip: an Onde Verte single ticket for 1-2 zones (CHF 4.40, or 2.30 with a half-fare card or
 * up to age 16). Almost every trip inside the study area touches at most two zones (11, 14, 65). Free with the
 * same travel passes as in SwissPtCostModel: general abonnement, children under 6, junior card under 16, Gleis 7
 * at night under 25, and a regional subscription within its radius around home.</li>
 * <li>The surcharge (0 by default, a sensitivity test) applies to every ride, including feeder trips and pass
 * holders.</li>
 * </ul>
 */
public class ShuttleCostModel extends AbstractCostModel {
	public static final String NAME = "ShuttleCostModel";

	private final ShuttleConfigGroup config;
	private final SwissPersonPredictor personPredictor;
	private final SwissCostParameters costParameters;

	@Inject
	public ShuttleCostModel(ShuttleConfigGroup config, SwissPersonPredictor personPredictor,
			SwissCostParameters costParameters) {
		super(config.mode);
		this.config = config;
		this.personPredictor = personPredictor;
		this.costParameters = costParameters;
	}

	@Override
	public double calculateCost_MU(Person person, DiscreteModeChoiceTrip trip, List<? extends PlanElement> elements) {
		if (isFeederSegment(elements, config)) {
			return config.surcharge_CHF;
		}

		SwissPersonVariables variables = personPredictor.predictVariables(person, trip, elements);

		if (travelsFree(variables, trip)) {
			return config.surcharge_CHF;
		}

		boolean halfFare = variables.hasHalbtaxSubscription || variables.age_a <= 16;
		return (halfFare ? config.fareHalf_CHF : config.fare_CHF) + config.surcharge_CHF;
	}

	/** Same rules as SwissPtCostModel. */
	private boolean travelsFree(SwissPersonVariables variables, DiscreteModeChoiceTrip trip) {
		boolean night = trip.getDepartureTime() < 5 * 3600 || trip.getDepartureTime() >= 19 * 3600;

		if (variables.hasGeneralSubscription || variables.age_a < 6
				|| (variables.age_a < 16 && variables.hasJuniorSubscription)
				|| (variables.age_a < 25 && variables.hasGleis7Subscription && night)) {
			return true;
		}

		if (variables.hasRegionalSubscription) {
			double homeDistance_km = 1e-3 * Math.max(
					CoordUtils.calcEuclideanDistance(variables.homeLocation, trip.getOriginActivity().getCoord()),
					CoordUtils.calcEuclideanDistance(variables.homeLocation, trip.getDestinationActivity().getCoord()));
			return homeDistance_km <= costParameters.ptRegionalRadius_km;
		}

		return false;
	}

	/**
	 * True if these plan elements are the shuttle part of a feeder trip. The trip router marks every leg with the
	 * mode the trip was routed for, so legs of a feeder trip carry the feeder mode.
	 */
	static boolean isFeederSegment(List<? extends PlanElement> elements, ShuttleConfigGroup config) {
		for (PlanElement element : elements) {
			if (element instanceof Leg leg && config.feederMode.equals(leg.getRoutingMode())) {
				return true;
			}
		}

		return false;
	}
}

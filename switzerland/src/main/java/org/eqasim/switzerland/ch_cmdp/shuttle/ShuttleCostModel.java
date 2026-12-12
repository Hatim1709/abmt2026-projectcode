package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.List;

import org.eqasim.core.simulation.mode_choice.cost.CostModel;
import org.eqasim.switzerland.ch_cmdp.mode_choice.costs.SwissPtCostModel;
import org.eqasim.switzerland.ch_cmdp.mode_choice.costs.pt.SwissPtStageCostCalculator;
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
 * Fare of a shuttle ride as the mode choice sees it (design decision: the shuttle is part of the normal public
 * transport ticket), for every service.
 *
 * <ul>
 * <li>Shuttle part of a feeder trip: only the surcharge here. With zone-exact fares, the feeder estimator prices the
 * whole trip (shuttle and train) as one ticket, see {@link ShuttleFeederUtilityEstimator}; with flat fares the train
 * ticket covers the shuttle.</li>
 * <li>Shuttle-only trip, zone-exact fares ({@link ShuttleServiceConfigGroup#zoneFares}, the default since the
 * consolidation): the Swiss public transport fare calculator prices the ride like a bus ride between its stops,
 * counting the zones passed through (see {@link ShuttleFares}); passes, half fare and children as for public
 * transport.</li>
 * <li>Shuttle-only trip, flat fares (first Entre-deux-Lacs runs): an Onde Verte single ticket for 1-2 zones (CHF
 * 4.40, or 2.30 with a half-fare card or up to age 16), free with the same travel passes as in SwissPtCostModel.</li>
 * <li>The surcharge (0 by default, a sensitivity test) applies to every ride, including feeder trips and pass
 * holders.</li>
 * </ul>
 */
public class ShuttleCostModel implements CostModel {
	public static final String NAME = "ShuttleCostModel";

	private final ShuttleServices services;
	private final ShuttleFares fares;
	private final SwissPersonPredictor personPredictor;
	private final SwissCostParameters costParameters;
	private final SwissPtCostModel zoneCostModel;

	@Inject
	public ShuttleCostModel(ShuttleServices services, ShuttleFares fares, SwissPersonPredictor personPredictor,
			SwissCostParameters costParameters, SwissPtStageCostCalculator stageCostCalculator) {
		this.services = services;
		this.fares = fares;
		this.personPredictor = personPredictor;
		this.costParameters = costParameters;
		this.zoneCostModel = fares == null ? null // unit tests without zone fares
				: fares.createCostModel(costParameters, personPredictor, stageCostCalculator);
	}

	@Override
	public double calculateCost_MU(Person person, DiscreteModeChoiceTrip trip, List<? extends PlanElement> elements) {
		ShuttleServiceConfigGroup service = services.ofElements(elements).config();

		if (isFeederSegment(elements, services)) {
			return service.surcharge_CHF;
		}

		if (service.zoneFares) {
			if (zoneCostModel == null) {
				throw new IllegalStateException("Zone fares for " + service.name + " but no fare data");
			}
			return zoneCostModel.calculateCost_MU(person, trip, fares.forPricing(elements)) + service.surcharge_CHF;
		}

		SwissPersonVariables variables = personPredictor.predictVariables(person, trip, elements);

		if (travelsFree(variables, trip)) {
			return service.surcharge_CHF;
		}

		boolean halfFare = variables.hasHalbtaxSubscription || variables.age_a <= 16;
		return (halfFare ? service.fareHalf_CHF : service.fare_CHF) + service.surcharge_CHF;
	}

	/** Same rules as SwissPtCostModel (flat fares only). */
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
	 * mode the trip was routed for, so legs of a feeder trip carry a feeder mode.
	 */
	static boolean isFeederSegment(List<? extends PlanElement> elements, ShuttleServices services) {
		for (PlanElement element : elements) {
			if (element instanceof Leg leg && leg.getRoutingMode() != null
					&& services.isFeederMode(leg.getRoutingMode())) {
				return true;
			}
		}

		return false;
	}
}

package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.List;
import java.util.Locale;

import org.eqasim.core.components.calibration.VariablesWriter;
import org.eqasim.core.simulation.mode_choice.utilities.predictors.PtPredictor;
import org.eqasim.core.simulation.mode_choice.utilities.variables.PtVariables;
import org.eqasim.switzerland.ch_cmdp.mode_choice.parameters.SwissCmdpModeParameters;
import org.eqasim.switzerland.ch_cmdp.mode_choice.parameters.SwissCostParameters;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.estimators.SwissPtDetailedUtilityEstimator;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.estimators.Utils;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.predictors.SwissPersonPredictor;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.variables.SwissPersonVariables;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;

import com.google.inject.Inject;

/**
 * Utility of the shuttle in the mode choice: the shuttle is valued like public transport, as in the Kelheim
 * study (Schlenther and Nagel 2025): its times and its fare enter the Swiss public transport utility with the
 * public transport parameters (calibrated_dmc_parameters.yml), plus the constant of the trip's service
 * ({@link ShuttleServiceConfigGroup#alpha_u}, 0 by default). The parameters are to be confirmed with the course team.
 *
 * <ul>
 * <li>Shuttle-only trip: the full public transport utility (constant, person and trip terms, times, fare) with
 * the shuttle's times from {@link ShuttlePredictor} and no transfers.</li>
 * <li>Shuttle part of a feeder trip: eqasim's feeder estimator adds this to the public transport utility of the
 * train part, which already contains the constant and the person and trip terms. So only the shuttle constant,
 * the shuttle's times and its surcharge are added here.</li>
 * </ul>
 *
 * <p>Note: with the calibrated parameters a minute of waiting weighs far less than a minute in the vehicle
 * (-0.02 against -0.231 per 10 minutes, the time scale of the Swiss utility), so the split between waiting and
 * riding matters.
 *
 * <p>A utility that is not a valid number is reported and replaced, see {@link ShuttleDiagnostics}.
 */
public class ShuttleUtilityEstimator extends SwissPtDetailedUtilityEstimator {
	public static final String NAME = "ShuttleUtilityEstimator";

	private final SwissCmdpModeParameters parameters;
	private final SwissPersonPredictor personPredictor;
	private final ShuttlePredictor shuttlePredictor;
	private final ShuttleServices services;
	private final ShuttleDiagnostics diagnostics;

	@Inject
	public ShuttleUtilityEstimator(SwissCmdpModeParameters parameters, PtPredictor ptPredictor,
			SwissPersonPredictor personPredictor, VariablesWriter variablesWriter, SwissCostParameters costParameters,
			ShuttlePredictor shuttlePredictor, ShuttleServices services, ShuttleDiagnostics diagnostics) {
		super(parameters, ptPredictor, personPredictor, variablesWriter, costParameters);
		this.parameters = parameters;
		this.personPredictor = personPredictor;
		this.shuttlePredictor = shuttlePredictor;
		this.services = services;
		this.diagnostics = diagnostics;
	}

	@Override
	public double estimateUtility(Person person, DiscreteModeChoiceTrip trip, List<? extends PlanElement> elements) {
		SwissPersonVariables personVariables = personPredictor.predictVariables(person, trip, elements);
		PtVariables variables = shuttlePredictor.predictVariables(person, trip, elements);

		double alpha_u = services.ofElements(elements).config().alpha_u;

		if (ShuttleCostModel.isFeederSegment(elements, services)) {
			double utility = estimateTimeUtility(alpha_u, variables) + estimateFeederCostUtility(variables, personVariables);
			return diagnostics.check(ShuttleDiagnostics.FEEDER_SEGMENT, utility, () -> describe(variables,
					personVariables, estimateFeederCostUtility(variables, personVariables), elements));
		}

		double utility = estimateShuttleTripUtility(alpha_u, person, trip, variables, personVariables);
		return diagnostics.check(ShuttleDiagnostics.SHUTTLE, utility, () -> describe(variables, personVariables,
				estimateMonetaryCostUtility(variables, personVariables), elements));
	}

	/** Shuttle constant and times. */
	private double estimateTimeUtility(double alpha_u, PtVariables variables) {
		double utility = alpha_u;
		utility += estimateAccessEgressTimeUtility(variables);
		utility += estimateInVehicleTimeUtility(variables);
		utility += estimateWaitingTimeUtility(variables);
		return utility;
	}

	/** Shuttle part of a feeder trip: only the surcharge, valued as in the public transport utility. */
	private double estimateFeederCostUtility(PtVariables variables, SwissPersonVariables personVariables) {
		return parameters.betaCost_u_MU
				* Utils.interaction(variables.euclideanDistance_km, personVariables.income, parameters)
				* variables.cost_MU;
	}

	/** The terms and inputs of the utility, for the log; no person IDs, locations or clock times. */
	private String describe(PtVariables variables, SwissPersonVariables personVariables, double costUtility,
			List<? extends PlanElement> elements) {
		return String.format(Locale.ROOT,
				"Terms: walking %.3f, in vehicle %.3f, waiting %.3f, cost %.3f; variables: %s; income %s; legs: %s",
				estimateAccessEgressTimeUtility(variables), estimateInVehicleTimeUtility(variables),
				estimateWaitingTimeUtility(variables), costUtility, ShuttleDiagnostics.describe(variables),
				ShuttleDiagnostics.describeValue(personVariables.income), ShuttleDiagnostics.describeLegs(elements));
	}

	/** Shuttle-only trip: the full public transport utility with the shuttle's times and fare. */
	private double estimateShuttleTripUtility(double alpha_u, Person person, DiscreteModeChoiceTrip trip,
			PtVariables variables, SwissPersonVariables personVariables) {
		double utility = estimateTimeUtility(alpha_u, variables);

		// the remaining terms of the public transport utility, in the same order as there
		utility += estimateConstantUtility();
		utility += estimateLineSwitchUtility(variables);
		utility += estimateMonetaryCostUtility(variables, personVariables);
		utility += estimateAgeUtility(personVariables);
		utility += estimateSexUtility(personVariables);
		utility += estimateRetiredUtility(personVariables);
		utility += estimateJuniorUtility(personVariables);
		utility += estimateLowIncomeUtility(personVariables);
		utility += estimateHighIncomeUtility(personVariables);
		utility += estimateHomeDestinationUtility(trip);
		utility += estimateWorkDestinationUtility(trip);
		utility += estimateEducationDestinationUtility(trip);
		utility += estimateShoppingDestinationUtility(trip);
		utility += estimateLeisureDestinationUtility(trip);
		utility += estimateOtherDestinationUtility(trip);
		utility += estimateHomeOriginUtility(trip);
		utility += estimateDensitiesUtility(trip);
		utility += estimateRegionalUtility(personVariables);
		utility += estimateShortDistanceUtility(trip);
		utility += estimateLongDistanceUtility(trip);
		utility += estimateUrbanDestinationUtility(trip);
		utility += estimateUrbancoreDestinationUtility(trip);
		utility += estimateCantonUtility(person);
		utility += estimateServiceQualityUtility(personVariables, trip);
		return utility;
	}
}

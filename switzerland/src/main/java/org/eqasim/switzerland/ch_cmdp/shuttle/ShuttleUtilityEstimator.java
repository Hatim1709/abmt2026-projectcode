package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.List;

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
 * public transport parameters (calibrated_dmc_parameters.yml), plus a shuttle constant
 * {@link ShuttleConfigGroup#alpha_u} (0 by default). The parameters are to be confirmed with the course team.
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
 * (-0.02 against -0.231), so the split between waiting and riding matters.
 */
public class ShuttleUtilityEstimator extends SwissPtDetailedUtilityEstimator {
	public static final String NAME = "ShuttleUtilityEstimator";

	private final SwissCmdpModeParameters parameters;
	private final SwissPersonPredictor personPredictor;
	private final ShuttlePredictor shuttlePredictor;
	private final ShuttleConfigGroup config;

	@Inject
	public ShuttleUtilityEstimator(SwissCmdpModeParameters parameters, PtPredictor ptPredictor,
			SwissPersonPredictor personPredictor, VariablesWriter variablesWriter, SwissCostParameters costParameters,
			ShuttlePredictor shuttlePredictor, ShuttleConfigGroup config) {
		super(parameters, ptPredictor, personPredictor, variablesWriter, costParameters);
		this.parameters = parameters;
		this.personPredictor = personPredictor;
		this.shuttlePredictor = shuttlePredictor;
		this.config = config;
	}

	@Override
	public double estimateUtility(Person person, DiscreteModeChoiceTrip trip, List<? extends PlanElement> elements) {
		SwissPersonVariables personVariables = personPredictor.predictVariables(person, trip, elements);
		PtVariables variables = shuttlePredictor.predictVariables(person, trip, elements);

		double utility = config.alpha_u;
		utility += estimateAccessEgressTimeUtility(variables);
		utility += estimateInVehicleTimeUtility(variables);
		utility += estimateWaitingTimeUtility(variables);

		if (ShuttleCostModel.isFeederSegment(elements, config)) {
			utility += parameters.betaCost_u_MU
					* Utils.interaction(variables.euclideanDistance_km, personVariables.income, parameters)
					* variables.cost_MU;
			return utility;
		}

		// Shuttle-only trip: the remaining terms of the public transport utility, in the same order as there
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

package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import org.eqasim.core.components.config.EqasimConfigGroup;
import org.eqasim.core.simulation.mode_choice.utilities.UtilityEstimator;
import org.eqasim.core.simulation.mode_choice.utilities.predictors.PredictorUtils;
import org.eqasim.core.simulation.mode_choice.utilities.predictors.PtPredictor;
import org.eqasim.core.simulation.mode_choice.utilities.variables.PtVariables;
import org.eqasim.core.simulation.modes.feeder_drt.config.MultiModeFeederDrtConfigGroup;
import org.eqasim.core.simulation.modes.feeder_drt.mode_choice.utilities.estimator.DefaultFeederDrtUtilityEstimator;
import org.eqasim.core.simulation.modes.feeder_drt.router.FeederDrtRoutingModule;
import org.eqasim.core.simulation.modes.feeder_drt.router.FeederDrtRoutingModule.FeederDrtTripSegmentType;
import org.eqasim.switzerland.ch_cmdp.mode_choice.costs.SwissPtCostModel;
import org.eqasim.switzerland.ch_cmdp.mode_choice.costs.pt.SwissPtStageCostCalculator;
import org.eqasim.switzerland.ch_cmdp.mode_choice.parameters.SwissCmdpModeParameters;
import org.eqasim.switzerland.ch_cmdp.mode_choice.parameters.SwissCostParameters;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.estimators.Utils;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.predictors.SwissPersonPredictor;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.pt.routes.TransitPassengerRoute;

import com.google.inject.Inject;
import com.google.inject.Provider;

/**
 * eqasim's utility of a shuttle + train (feeder) trip (DefaultFeederDrtUtilityEstimator: the public transport
 * utility of the train part plus the shuttle utility of each shuttle part), with two additions.
 *
 * <ul>
 * <li><b>Rounding of the train part's start.</b> The train part is routed from the moment the shuttle arrives,
 * a time with a fraction of a second. The rail router (SwissRailRaptor) counts in whole seconds, so the walk
 * from the shuttle stop to the platform can get a duration slightly below zero (between -1 and 0 s). The Swiss
 * public transport utility raises walking time to a power below one (0.449), which is not a number for a
 * negative time, and the whole option became invalid (found with the synthetic smoke test, 9 December 2026).
 * Here such legs count as lasting 0 s, for the utility only; the plan is not changed. Ordinary public
 * transport trips start at whole seconds and are not affected.</li>
 * <li><b>Wait at the station</b> ({@link ShuttleServiceConfigGroup#valueStationWait}, on by default). eqasim's public
 * transport predictor leaves out the wait before the first vehicle, because a traveller can time a departure from
 * home to the timetable. After a shuttle ride that is not possible: the traveller waits at the station from the
 * shuttle's arrival until the train leaves. That wait is added here, valued with the public transport waiting
 * parameters, for every train part that follows a shuttle part (shuttle to the train; a shuttle from the train
 * home has its own waiting time in {@link ShuttlePredictor}). See {@link #stationWait_s}.</li>
 * <li><b>Change between shuttle and train</b> ({@link ShuttleServiceConfigGroup#valueTransfer}, on by default). A bus +
 * train trip pays the public transport line-switch term for its change; eqasim values the train part of a
 * feeder trip on its own, where the change from or to the shuttle does not appear. Each such change is added
 * to the train part's line switches here, see {@link #estimateTransferUtility}.</li>
 * <li><b>One ticket for the whole trip</b> (services with {@link ShuttleServiceConfigGroup#zoneFares}, decision 6 of
 * the consolidation). eqasim prices the train part on its own; here the whole trip, shuttle rides included, is
 * priced as one public transport ticket by the Swiss fare calculator (shuttle rides as rides between their stops,
 * see {@link ShuttleFares}), and the difference to the train part's price is added with the public transport cost
 * parameters. See {@link #estimateWholeTicketUtility}.</li>
 * <li><b>Guard.</b> If the sum is still not a valid number, each part is logged and the option made
 * unavailable, see {@link ShuttleDiagnostics}. A shuttle part with an invalid utility is already reported by
 * {@link ShuttleUtilityEstimator}; the sum then contains {@link ShuttleDiagnostics#INVALID_UTILITY}.</li>
 * </ul>
 *
 * <p>{@link ShuttleModule} installs it in place of eqasim's estimator, under the name the config uses.
 */
public class ShuttleFeederUtilityEstimator extends DefaultFeederDrtUtilityEstimator {
	/** Leg durations between this many seconds below zero and zero are rounding errors, counted as 0 s. */
	static final double ROUNDING_TOLERANCE_S = 1.0;

	private static final Logger logger = LogManager.getLogger(ShuttleFeederUtilityEstimator.class);

	/** The first whole-trip price is logged once per run, to show in the log that it is in use. */
	private static final AtomicBoolean WHOLE_TICKET_LOGGED = new AtomicBoolean(false);

	private final Map<String, UtilityEstimator> ptEstimators;
	private final Map<String, UtilityEstimator> drtEstimators;
	private final ShuttleDiagnostics diagnostics;
	private final PtPredictor ptPredictor;
	private final ShuttlePredictor shuttlePredictor;
	private final ShuttleServices services;
	private final SwissCmdpModeParameters parameters;
	private final ShuttleFares fares;
	private final SwissPersonPredictor personPredictor;
	private final SwissPtCostModel wholeTicketCostModel;

	public ShuttleFeederUtilityEstimator(Map<String, UtilityEstimator> ptEstimators,
			Map<String, UtilityEstimator> drtEstimators, ShuttleDiagnostics diagnostics, PtPredictor ptPredictor,
			ShuttlePredictor shuttlePredictor, ShuttleServices services, SwissCmdpModeParameters parameters,
			ShuttleFares fares, SwissPersonPredictor personPredictor, SwissCostParameters costParameters,
			SwissPtStageCostCalculator stageCostCalculator) {
		super(ptEstimators, drtEstimators);
		this.ptEstimators = ptEstimators;
		this.drtEstimators = drtEstimators;
		this.diagnostics = diagnostics;
		this.ptPredictor = ptPredictor;
		this.shuttlePredictor = shuttlePredictor;
		this.services = services;
		this.parameters = parameters;
		this.fares = fares;
		this.personPredictor = personPredictor;
		this.wholeTicketCostModel = fares == null ? null
				: fares.createCostModel(costParameters, personPredictor, stageCostCalculator);
	}

	@Override
	public double estimateUtility(Person person, DiscreteModeChoiceTrip trip, List<? extends PlanElement> elements) {
		List<? extends PlanElement> rounded = withoutRoundingErrors(elements);
		ShuttleServiceConfigGroup config = services.ofElements(rounded).config();
		double utility = super.estimateUtility(person, trip, rounded);

		if (config.valueStationWait) {
			utility += estimateStationWaitUtility(person, trip, rounded);
		}

		if (config.valueTransfer) {
			utility += estimateTransferUtility(person, trip, rounded);
		}

		if (config.zoneFares && wholeTicketCostModel != null) {
			utility += estimateWholeTicketUtility(person, trip, rounded);
		}

		if (Double.isFinite(utility)) {
			return ShuttleDiagnostics.isInvalid(utility) ? ShuttleDiagnostics.INVALID_UTILITY : utility;
		}

		return diagnostics.check(ShuttleDiagnostics.FEEDER, utility, () -> describeParts(person, trip, rounded));
	}

	/**
	 * Utility of the waits at the station: for each train part that follows a shuttle part, the wait of
	 * {@link #stationWait_s}, added to the train part's other waits and valued as in the Swiss public transport
	 * utility (SwissPtDetailedUtilityEstimator, whose correction of the variables is switched off). 0 if the trip
	 * has no change from the shuttle to the train.
	 */
	double estimateStationWaitUtility(Person person, DiscreteModeChoiceTrip trip,
			List<? extends PlanElement> elements) {
		List<List<PlanElement>> parts = split(elements);
		double delayShare = services.ofElements(elements).config().delayShare;
		double utility = 0.0;

		for (int i = 1; i < parts.size(); i++) {
			if (isTrainPart(parts.get(i)) && hasShuttleRide(parts.get(i - 1))) {
				double stationWait_min = stationWait_s(parts.get(i - 1), parts.get(i), delayShare) / 60.0;
				double otherWaits_min = ptPredictor.predict(person, trip, parts.get(i)).waitingTime_min;
				utility += waitingUtility(otherWaits_min + stationWait_min) - waitingUtility(otherWaits_min);
			}
		}

		return utility;
	}

	private double waitingUtility(double waitingTime_min) {
		return parameters.pt.betaWaitingTime_u_min
				* Math.pow(waitingTime_min / parameters.timeScale_min, parameters.pt.waitingTimeExponent);
	}

	/**
	 * Utility of the changes between the shuttle and the train: for each train part, the changes to and from
	 * neighbouring shuttle rides are added to the line switches inside the train part and valued as in the Swiss
	 * public transport utility (betaLineSwitch_u x switches ^ lineSwitchExponent). A bus + train trip pays this
	 * for its change; eqasim's feeder estimator values the train part alone, where the change does not appear.
	 * 0 if the trip has no shuttle ride next to a train part.
	 */
	double estimateTransferUtility(Person person, DiscreteModeChoiceTrip trip, List<? extends PlanElement> elements) {
		List<List<PlanElement>> parts = split(elements);
		double utility = 0.0;

		for (int i = 0; i < parts.size(); i++) {
			if (isTrainPart(parts.get(i))) {
				int changes = 0;

				if (i > 0 && hasShuttleRide(parts.get(i - 1))) {
					changes++;
				}

				if (i + 1 < parts.size() && hasShuttleRide(parts.get(i + 1))) {
					changes++;
				}

				if (changes > 0) {
					int switches = ptPredictor.predict(person, trip, parts.get(i)).numberOfLineSwitches;
					utility += lineSwitchUtility(switches + changes) - lineSwitchUtility(switches);
				}
			}
		}

		return utility;
	}

	private double lineSwitchUtility(double lineSwitches) {
		return parameters.pt.betaLineSwitch_u * Math.pow(lineSwitches, parameters.pt.lineSwitchExponent);
	}

	/**
	 * Utility of pricing the whole trip as one ticket instead of the train part alone: the price of the whole trip
	 * (shuttle rides as public transport rides between their stops, {@link ShuttleFares}) minus the prices of its
	 * train parts, valued with the public transport cost parameters (betaCost x distance and income interaction, as
	 * in SwissPtDetailedUtilityEstimator; its distance correction is the same in both and cancels). eqasim's feeder
	 * estimator passes the whole trip to the train part's estimator, so the interaction uses the whole trip's
	 * distance there too.
	 *
	 * <p>Both prices come from the same uncached calculator: eqasim's route predictor caches its result per trip, and
	 * the same trip is priced for several modes and parts here.
	 */
	double estimateWholeTicketUtility(Person person, DiscreteModeChoiceTrip trip, List<? extends PlanElement> elements) {
		double trainParts_CHF = 0.0;
		for (List<PlanElement> part : split(elements)) {
			if (isTrainPart(part)) {
				trainParts_CHF += wholeTicketCostModel.calculateCost_MU(person, trip, part);
			}
		}

		double whole_CHF = wholeTicketCostModel.calculateCost_MU(person, trip, fares.forPricing(elements));
		double interaction = Utils.interaction(PredictorUtils.calculateEuclideanDistance_km(trip),
				personPredictor.predictVariables(person, trip, elements).income, parameters);
		double utility = parameters.betaCost_u_MU * interaction * (whole_CHF - trainParts_CHF);

		if (WHOLE_TICKET_LOGGED.compareAndSet(false, true)) {
			logger.info(String.format(Locale.ROOT, "Whole-trip ticket in use: first shuttle + train trip priced CHF %.2f "
					+ "as one ticket, CHF %.2f for its train parts alone, utility %+.4f", whole_CHF, trainParts_CHF,
					utility));
		}

		return utility;
	}

	/** Whether the part contains a ride with a shuttle (a part of walking legs only does not). */
	private boolean hasShuttleRide(List<PlanElement> part) {
		return !isTrainPart(part)
				&& TripStructureUtils.getLegs(part).stream().anyMatch(leg -> services.isDrtMode(leg.getMode()));
	}

	/**
	 * Expected wait at the station in seconds, from the shuttle's arrival to the boarding of the first train.
	 *
	 * <p>The train part is routed from the shuttle's latest arrival: in the plan the shuttle leg lasts the maximum
	 * travel time of the service promise. The routed wait before the first train (boarding time minus the train
	 * leg's departure) is therefore the wait if the shuttle arrives as late as allowed. On average it arrives
	 * earlier, by the part of the leg's duration that {@link ShuttlePredictor} does not expect to be used (the
	 * leg's duration minus the expected wait and ride), and the traveller waits that much longer at the station.
	 * Walks to the platform are not included; the public transport utility values them as walking.
	 */
	static double stationWait_s(List<PlanElement> shuttlePart, List<PlanElement> trainPart, double delayShare) {
		double unusedSlack_s = 0.0;

		for (Leg leg : TripStructureUtils.getLegs(shuttlePart)) {
			if (leg.getRoute() instanceof DrtRoute route) {
				double legDuration_s = leg.getTravelTime().isDefined() ? leg.getTravelTime().seconds()
						: route.getMaxTravelTime();
				double[] waitAndRide = ShuttlePredictor.expectedWaitAndRide(route.getDirectRideTime(),
						route.getMaxTravelTime(), route.getConstraints().getMaxWaitTime(), delayShare);
				unusedSlack_s += Math.max(0.0, legDuration_s - waitAndRide[0] - waitAndRide[1]);
			}
		}

		double routedWait_s = 0.0;

		for (Leg leg : TripStructureUtils.getLegs(trainPart)) {
			if (leg.getRoute() instanceof TransitPassengerRoute route) {
				if (route.getBoardingTime().isDefined() && leg.getDepartureTime().isDefined()) {
					routedWait_s = Math.max(0.0, route.getBoardingTime().seconds() - leg.getDepartureTime().seconds());
				}

				break;
			}
		}

		return routedWait_s + unusedSlack_s;
	}

	/** Whether the part is the train part of a feeder trip (eqasim's segment type MAIN on its first leg). */
	private static boolean isTrainPart(List<PlanElement> part) {
		List<Leg> legs = TripStructureUtils.getLegs(part);
		return !legs.isEmpty() && FeederDrtTripSegmentType.MAIN
				.equals(legs.get(0).getAttributes().getAttribute(FeederDrtRoutingModule.CURRENT_SEGMENT_TYPE_ATTR));
	}

	/**
	 * The elements with legs of a duration just below zero (rounding, see the class description) replaced by
	 * copies lasting 0 s. Returns the same list if there are none.
	 */
	static List<? extends PlanElement> withoutRoundingErrors(List<? extends PlanElement> elements) {
		List<PlanElement> result = null;

		for (int i = 0; i < elements.size(); i++) {
			if (elements.get(i) instanceof Leg leg && leg.getTravelTime().isDefined()
					&& leg.getTravelTime().seconds() < 0.0
					&& leg.getTravelTime().seconds() >= -ROUNDING_TOLERANCE_S) {
				if (result == null) {
					result = new ArrayList<>(elements);
				}
				result.set(i, copyLastingZero(leg));
			}
		}

		return result == null ? elements : result;
	}

	/** Copy of the leg with a duration of 0 s (mode, routing mode, departure, route and attributes kept). */
	private static Leg copyLastingZero(Leg leg) {
		Leg copy = PopulationUtils.createLeg(leg.getMode());
		copy.setRoutingMode(leg.getRoutingMode());
		leg.getDepartureTime().ifDefined(copy::setDepartureTime);
		copy.setTravelTime(0.0);
		copy.setRoute(leg.getRoute());
		leg.getAttributes().getAsMap().forEach(copy.getAttributes()::putAttribute);
		return copy;
	}

	/** Each part (train or shuttle) with its utility, its mode choice variables and its legs. */
	private String describeParts(Person person, DiscreteModeChoiceTrip trip, List<? extends PlanElement> elements) {
		StringJoiner text = new StringJoiner(" || ", "Parts: ", "");

		for (List<PlanElement> part : split(elements)) {
			Leg leg = TripStructureUtils.getLegs(part).get(0);
			boolean train = isTrainPart(part);

			UtilityEstimator estimator = (train ? ptEstimators : drtEstimators).get(leg.getRoutingMode());
			double partUtility = estimator.estimateUtility(person, trip, part);

			// computed afresh, without the cache of the estimators' predictors
			PtVariables variables = train ? ptPredictor.predict(person, trip, part)
					: shuttlePredictor.predictVariables(person, trip, part);

			text.add(String.format(Locale.ROOT, "%s part: utility %.3f; variables: %s; legs: %s",
					train ? "train" : "shuttle", partUtility, ShuttleDiagnostics.describe(variables),
					ShuttleDiagnostics.describeLegs(part)));
		}

		ShuttleServiceConfigGroup config = services.ofElements(elements).config();

		if (config.zoneFares && wholeTicketCostModel != null) {
			text.add(String.format(Locale.ROOT, "whole ticket utility %.4f",
					estimateWholeTicketUtility(person, trip, elements)));
		}

		if (config.valueStationWait) {
			text.add(String.format(Locale.ROOT, "station wait utility %.4f",
					estimateStationWaitUtility(person, trip, elements)));
		}

		if (config.valueTransfer) {
			text.add(String.format(Locale.ROOT, "transfer utility %.4f",
					estimateTransferUtility(person, trip, elements)));
		}

		return text.toString();
	}

	/** The parts of a feeder trip, split at its interaction activities as in DefaultFeederDrtUtilityEstimator. */
	static List<List<PlanElement>> split(List<? extends PlanElement> elements) {
		List<List<PlanElement>> parts = new ArrayList<>();
		List<PlanElement> current = new ArrayList<>();
		String interactionType = null;

		for (PlanElement element : elements) {
			if (element instanceof Activity activity && activity.getType().equals(interactionType)) {
				parts.add(current);
				current = new ArrayList<>();
				continue;
			}

			current.add(element);

			if (interactionType == null && element instanceof Leg leg) {
				interactionType = leg.getRoutingMode() + " interaction";
			}
		}

		if (!current.isEmpty()) {
			parts.add(current);
		}

		return parts;
	}

	/** Builds the estimator as EqasimFeederDrtModeChoiceModule does, with the guard. */
	public static class Factory implements Provider<DefaultFeederDrtUtilityEstimator> {
		private final EqasimConfigGroup eqasimConfig;
		private final MultiModeFeederDrtConfigGroup feederConfig;
		private final Map<String, Provider<UtilityEstimator>> estimatorProviders;
		private final ShuttleDiagnostics diagnostics;
		private final Provider<PtPredictor> ptPredictorProvider;
		private final Provider<ShuttlePredictor> shuttlePredictorProvider;
		private final ShuttleServices services;
		private final SwissCmdpModeParameters parameters;
		private final ShuttleFares fares;
		private final Provider<SwissPersonPredictor> personPredictorProvider;
		private final SwissCostParameters costParameters;
		private final SwissPtStageCostCalculator stageCostCalculator;

		@Inject
		public Factory(EqasimConfigGroup eqasimConfig, MultiModeFeederDrtConfigGroup feederConfig,
				Map<String, Provider<UtilityEstimator>> estimatorProviders, ShuttleDiagnostics diagnostics,
				Provider<PtPredictor> ptPredictorProvider, Provider<ShuttlePredictor> shuttlePredictorProvider,
				ShuttleServices services, SwissCmdpModeParameters parameters, ShuttleFares fares,
				Provider<SwissPersonPredictor> personPredictorProvider, SwissCostParameters costParameters,
				SwissPtStageCostCalculator stageCostCalculator) {
			this.eqasimConfig = eqasimConfig;
			this.feederConfig = feederConfig;
			this.estimatorProviders = estimatorProviders;
			this.diagnostics = diagnostics;
			this.ptPredictorProvider = ptPredictorProvider;
			this.shuttlePredictorProvider = shuttlePredictorProvider;
			this.services = services;
			this.parameters = parameters;
			this.fares = fares;
			this.personPredictorProvider = personPredictorProvider;
			this.costParameters = costParameters;
			this.stageCostCalculator = stageCostCalculator;
		}

		@Override
		public DefaultFeederDrtUtilityEstimator get() {
			Map<String, UtilityEstimator> ptEstimators = feederConfig.getModalElements().stream()
					.collect(Collectors.toMap(cfg -> cfg.mode,
							cfg -> estimatorProviders.get(eqasimConfig.getEstimators().get(cfg.ptModeName)).get()));
			Map<String, UtilityEstimator> drtEstimators = feederConfig.getModalElements().stream()
					.collect(Collectors.toMap(cfg -> cfg.mode, cfg -> estimatorProviders
							.get(eqasimConfig.getEstimators().get(cfg.accessEgressModeName)).get()));

			return new ShuttleFeederUtilityEstimator(ptEstimators, drtEstimators, diagnostics,
					ptPredictorProvider.get(), shuttlePredictorProvider.get(), services, parameters, fares,
					personPredictorProvider.get(), costParameters, stageCostCalculator);
		}
	}
}

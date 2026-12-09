package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.stream.Collectors;

import org.eqasim.core.components.config.EqasimConfigGroup;
import org.eqasim.core.simulation.mode_choice.utilities.UtilityEstimator;
import org.eqasim.core.simulation.mode_choice.utilities.predictors.PtPredictor;
import org.eqasim.core.simulation.mode_choice.utilities.variables.PtVariables;
import org.eqasim.core.simulation.modes.feeder_drt.config.MultiModeFeederDrtConfigGroup;
import org.eqasim.core.simulation.modes.feeder_drt.mode_choice.utilities.estimator.DefaultFeederDrtUtilityEstimator;
import org.eqasim.core.simulation.modes.feeder_drt.router.FeederDrtRoutingModule;
import org.eqasim.core.simulation.modes.feeder_drt.router.FeederDrtRoutingModule.FeederDrtTripSegmentType;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.router.TripStructureUtils;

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

	private final Map<String, UtilityEstimator> ptEstimators;
	private final Map<String, UtilityEstimator> drtEstimators;
	private final ShuttleDiagnostics diagnostics;
	private final PtPredictor ptPredictor;
	private final ShuttlePredictor shuttlePredictor;

	public ShuttleFeederUtilityEstimator(Map<String, UtilityEstimator> ptEstimators,
			Map<String, UtilityEstimator> drtEstimators, ShuttleDiagnostics diagnostics, PtPredictor ptPredictor,
			ShuttlePredictor shuttlePredictor) {
		super(ptEstimators, drtEstimators);
		this.ptEstimators = ptEstimators;
		this.drtEstimators = drtEstimators;
		this.diagnostics = diagnostics;
		this.ptPredictor = ptPredictor;
		this.shuttlePredictor = shuttlePredictor;
	}

	@Override
	public double estimateUtility(Person person, DiscreteModeChoiceTrip trip, List<? extends PlanElement> elements) {
		List<? extends PlanElement> rounded = withoutRoundingErrors(elements);
		double utility = super.estimateUtility(person, trip, rounded);

		if (Double.isFinite(utility)) {
			return ShuttleDiagnostics.isInvalid(utility) ? ShuttleDiagnostics.INVALID_UTILITY : utility;
		}

		return diagnostics.check(ShuttleDiagnostics.FEEDER, utility, () -> describeParts(person, trip, rounded));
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
			boolean train = FeederDrtTripSegmentType.MAIN
					.equals(leg.getAttributes().getAttribute(FeederDrtRoutingModule.CURRENT_SEGMENT_TYPE_ATTR));

			UtilityEstimator estimator = (train ? ptEstimators : drtEstimators).get(leg.getRoutingMode());
			double partUtility = estimator.estimateUtility(person, trip, part);

			// computed afresh, without the cache of the estimators' predictors
			PtVariables variables = train ? ptPredictor.predict(person, trip, part)
					: shuttlePredictor.predictVariables(person, trip, part);

			text.add(String.format(Locale.ROOT, "%s part: utility %.3f; variables: %s; legs: %s",
					train ? "train" : "shuttle", partUtility, ShuttleDiagnostics.describe(variables),
					ShuttleDiagnostics.describeLegs(part)));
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

		@Inject
		public Factory(EqasimConfigGroup eqasimConfig, MultiModeFeederDrtConfigGroup feederConfig,
				Map<String, Provider<UtilityEstimator>> estimatorProviders, ShuttleDiagnostics diagnostics,
				Provider<PtPredictor> ptPredictorProvider, Provider<ShuttlePredictor> shuttlePredictorProvider) {
			this.eqasimConfig = eqasimConfig;
			this.feederConfig = feederConfig;
			this.estimatorProviders = estimatorProviders;
			this.diagnostics = diagnostics;
			this.ptPredictorProvider = ptPredictorProvider;
			this.shuttlePredictorProvider = shuttlePredictorProvider;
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
					ptPredictorProvider.get(), shuttlePredictorProvider.get());
		}
	}
}

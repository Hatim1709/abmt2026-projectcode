package org.eqasim.switzerland.ch_cmdp.shuttle;

import org.eqasim.core.simulation.mode_choice.AbstractEqasimExtension;
import org.eqasim.core.simulation.modes.feeder_drt.config.MultiModeFeederDrtConfigGroup;
import org.eqasim.core.simulation.modes.feeder_drt.mode_choice.utilities.estimator.DefaultFeederDrtUtilityEstimator;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.NetworkOfDistances;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.ZonalRegistry;
import org.matsim.api.core.v01.Scenario;
import org.matsim.core.config.Config;
import org.matsim.core.router.AnalysisMainModeIdentifier;

import com.google.inject.Provides;
import com.google.inject.Singleton;

/**
 * Registers the shuttles' mode choice components under the names the config refers to. Active only when the
 * config contains the "shuttle" group (see SwitzerlandConfigurator). One set of components serves every service
 * of the run; each component finds the service of a trip by its modes ({@link ShuttleServices}).
 *
 * <p>The DRT simulation itself (vehicles, dispatching, stops) and the feeder modes come from the DRT and feeder
 * modules that eqasim's configurator already installs when their config groups are present.
 */
public class ShuttleModule extends AbstractEqasimExtension {
	@Override
	protected void installEqasimExtension() {
		bindModeAvailability(ShuttleModeAvailability.NAME).to(ShuttleModeAvailability.class);
		bindUtilityEstimator(ShuttleUtilityEstimator.NAME).to(ShuttleUtilityEstimator.class);
		bindCostModel(ShuttleCostModel.NAME).to(ShuttleCostModel.class);
		bindTripConstraintFactory(ShuttleConstraint.NAME).to(ShuttleConstraint.Factory.class);
		bind(ShuttlePredictor.class);
		bind(ShuttleCostModel.class); // also injected directly, into ShuttlePredictor

		// Guard against invalid utilities, see ShuttleDiagnostics: one instance, counts reported per iteration
		bind(ShuttleDiagnostics.class).in(Singleton.class);
		addControllerListenerBinding().to(ShuttleDiagnostics.class);

		// Feeder trips: eqasim's estimator with the guard and our additions. This binding replaces the one of
		// eqasim's EqasimFeederDrtModeChoiceModule because eqasim installs every module as an overriding module and
		// this one is registered later (SwitzerlandConfigurator).
		if (getConfig().getModules().containsKey(MultiModeFeederDrtConfigGroup.GROUP_NAME)) {
			bind(DefaultFeederDrtUtilityEstimator.class).toProvider(ShuttleFeederUtilityEstimator.Factory.class);
		}

		// Rejected requests: a substitute trip instead of the abort (decisions 1b and 1c of 12 December). Each
		// shuttle mode gets our passenger engine in place of DVRP's default one; the outcomes are counted per iteration.
		bind(ShuttleSubstitutes.class).in(Singleton.class);
		addControllerListenerBinding().to(ShuttleSubstitutes.class);
		for (ShuttleServiceConfigGroup service : ShuttleConfigGroup.get(getConfig()).getServices()) {
			installOverridingQSimModule(new ShuttlePassengerEngine.QSimModule(service.mode));
		}

		// Pooled share per shuttle (12 December): DRT's sharing tracker counts the events of every DRT mode, so
		// with two shuttles both drt_sharing_metrics files held the rides of both. Each mode gets a tracker that
		// counts only its own events.
		for (ShuttleServiceConfigGroup service : ShuttleConfigGroup.get(getConfig()).getServices()) {
			install(new ShuttleSharingMetricsTracker.Module(service.mode));
		}

		// ShuttleConfigGroup needs no binding: MATSim provides every config group of the config
	}

	/** Main mode in MATSim's outputs: fails on feeder trips by default, see ShuttleMainModeIdentifier. */
	@Provides
	@Singleton
	public AnalysisMainModeIdentifier provideAnalysisMainModeIdentifier(ShuttleServices services) {
		return new ShuttleMainModeIdentifier(services.allModes());
	}

	/** Services with their stops; stops and walking distance come from each DRT config group. */
	@Provides
	@Singleton
	public ShuttleServices provideShuttleServices(Config config) {
		return ShuttleServices.fromConfig(config);
	}

	/** Pricing routes for zone-exact fares, built once at the start. */
	@Provides
	@Singleton
	public ShuttleFares provideShuttleFares(ShuttleServices services, Scenario scenario, ZonalRegistry zones,
			NetworkOfDistances distances) {
		return new ShuttleFares(services, scenario.getNetwork(), scenario.getTransitSchedule(), zones, distances);
	}
}

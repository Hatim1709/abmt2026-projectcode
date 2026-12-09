package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.net.URL;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eqasim.core.simulation.mode_choice.AbstractEqasimExtension;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigGroup;
import org.matsim.core.router.AnalysisMainModeIdentifier;

import com.google.inject.Provides;
import com.google.inject.Singleton;

/**
 * Registers the shuttle's mode choice components under the names the config refers to. Active only when the
 * config contains the "shuttle" group (see SwitzerlandConfigurator).
 *
 * <p>The DRT simulation itself (vehicles, dispatching, stops) and the feeder mode come from the DRT and feeder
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

		// ShuttleConfigGroup needs no binding: MATSim provides every config group of the config
	}

	/** Main mode in MATSim's outputs: fails on feeder trips by default, see ShuttleMainModeIdentifier. */
	@Provides
	@Singleton
	public AnalysisMainModeIdentifier provideAnalysisMainModeIdentifier(ShuttleConfigGroup shuttleConfig) {
		Set<String> modes = new HashSet<>(List.of(shuttleConfig.mode));
		if (!shuttleConfig.feederMode.isEmpty()) {
			modes.add(shuttleConfig.feederMode);
		}
		return new ShuttleMainModeIdentifier(modes);
	}

	/** Stops and walking distance come from the shuttle's DRT config group, so they cannot disagree. */
	@Provides
	@Singleton
	public ShuttleStops provideShuttleStops(Config config, ShuttleConfigGroup shuttleConfig) {
		DrtConfigGroup drtConfig = MultiModeDrtConfigGroup.get(config).getModalElements().stream()
				.filter(c -> c.getMode().equals(shuttleConfig.mode)).findFirst()
				.orElseThrow(() -> new IllegalStateException("No DRT config for mode " + shuttleConfig.mode));
		URL stopsFile = ConfigGroup.getInputFileURL(config.getContext(), drtConfig.getTransitStopFile());
		double walkingDistance_m = drtConfig.addOrGetDrtOptimizationConstraintsParams()
				.addOrGetDefaultDrtOptimizationConstraintsSet().getMaxWalkDistance();
		return ShuttleStops.read(stopsFile, walkingDistance_m);
	}
}

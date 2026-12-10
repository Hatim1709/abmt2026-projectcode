package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eqasim.core.components.calibration.CalibrationConfigGroup;
import org.eqasim.core.components.config.EqasimConfigGroup;
import org.eqasim.core.components.fast_calibration.AlphaCalibratorConfig;
import org.eqasim.core.components.network_calibration.NetworkCalibrationConfigGroup;
import org.eqasim.core.simulation.modes.drt.utils.AdaptConfigForDrt;
import org.eqasim.core.simulation.modes.feeder_drt.config.MultiModeFeederDrtConfigGroup;
import org.eqasim.core.simulation.modes.feeder_drt.mode_choice.EqasimFeederDrtModeChoiceModule;
import org.eqasim.core.simulation.modes.feeder_drt.utils.AdaptConfigForFeederDrt;
import org.eqasim.switzerland.ch_cmdp.SwitzerlandConfigurator;
import org.eqasim.switzerland.ch_cmdp.transit_dwell.SampledTransitDwellConfigGroup;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSetImpl;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contribs.discrete_mode_choice.modules.config.DiscreteModeChoiceConfigGroup;
import org.matsim.core.config.CommandLine;
import org.matsim.core.config.CommandLine.ConfigurationException;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.QSimConfigGroup;
import org.matsim.core.utils.misc.Time;

/**
 * Writes the config of one run: a reference run (--shuttle false) or a run with the shuttle.
 *
 * <p>Both kinds of run get the same base settings, so that the shuttle is the only difference between them:
 * <ul>
 * <li>No calibration during the run: the calibrated values in the scenario stay fixed (network calibration stays
 * active, because it applies the calibrated road capacities, penalties and speeds, but updates nothing).</li>
 * <li>Optional sample size (--sample-size, e.g. 1.0 for a population cloned to 100%): road capacities and the
 * eqasim sample size follow it. Transit vehicles are scaled with RunSimulation's --samplingRateForPT.</li>
 * <li>The simulation runs from 00:00 to 30:00 regardless of when the last agent arrives (DRT needs this).</li>
 * </ul>
 *
 * <p>With the shuttle, it adds:
 * <ul>
 * <li>the DRT service "shuttle": stop-based, our stops and fleet, the service promise (maximum wait, maximum
 * travel time alpha * direct + beta, rejection if violated), stop duration and walking distance;</li>
 * <li>the feeder mode "shuttle_feeder" (shuttle to or from the three railway stations, then train), if a file
 * with the stations' stop IDs is given;</li>
 * <li>the shuttle's mode choice components ({@link ShuttleModule}) and the "shuttle" config group, with the
 * shuttle constant (--shuttle-constant, default 0) and, in shuttle + train trips, the valuation of the wait at the
 * station (--value-station-wait, default true) and of the change between shuttle and train as a transfer
 * (--value-transfer, default true).</li>
 * </ul>
 *
 * <p>Paths of new input files are written relative to the output config, which must be in the same folder as the
 * input config (so that the scenario's other relative paths still work). Any other config value can be set with
 * --config:module.param value, e.g. --config:controller.lastIteration 60.
 */
public class RunAdaptConfigForShuttle {
	private static final Logger logger = LogManager.getLogger(RunAdaptConfigForShuttle.class);

	/** Mode of the transit routes the feeder may NOT use for its by-mode stop search, see addFeeder. */
	static final String NO_TRANSIT_MODE = "none";

	public static class Options {
		public boolean shuttle = true;
		public String fleetPath; // relative to the config
		public String stopsPath; // relative to the config
		public List<String> feederStationIds = List.of(); // empty: no feeder mode
		public boolean useHubRule = true;
		public double surcharge_CHF = 0.0;
		public double maxWait_min = 15.0;
		public double alpha = 1.5;
		public double beta_min = 10.0;
		public double maxWalk_m = 550.0;
		public double stopDuration_s = 60.0;
		public int drtThreads = 8; // see addShuttle
		public double delayShare = 0.5;
		public double alpha_u = 0.0; // shuttle constant, see ShuttleConfigGroup
		public boolean valueStationWait = true; // see ShuttleConfigGroup
		public boolean valueTransfer = true; // see ShuttleConfigGroup
		public Double sampleSize = null; // null: keep the config's
	}

	public static void main(String[] args) throws ConfigurationException, IOException {
		CommandLine cmd = new CommandLine.Builder(args) //
				.requireOptions("input-config-path", "output-config-path") //
				.allowOptions("shuttle", "fleet-path", "stops-path", "feeder-station-ids-path", "use-hub-rule",
						"surcharge-chf", "max-wait-min", "alpha", "beta-min", "max-walk-m", "stop-duration-s", "drt-threads",
						"delay-share", "shuttle-constant", "value-station-wait", "value-transfer", "sample-size") //
				.build();

		Path inputConfigPath = Path.of(cmd.getOptionStrict("input-config-path")).toAbsolutePath().normalize();
		Path outputConfigPath = Path.of(cmd.getOptionStrict("output-config-path")).toAbsolutePath().normalize();

		if (!inputConfigPath.getParent().equals(outputConfigPath.getParent())) {
			throw new IllegalArgumentException("The output config must be in the same folder as the input config");
		}

		Path folder = outputConfigPath.getParent();

		Options options = new Options();
		options.shuttle = Boolean.parseBoolean(cmd.getOption("shuttle").orElse("true"));

		if (options.shuttle) {
			options.fleetPath = relative(folder, cmd.getOptionStrict("fleet-path"));
			options.stopsPath = relative(folder, cmd.getOptionStrict("stops-path"));

			if (cmd.hasOption("feeder-station-ids-path")) {
				options.feederStationIds = Files.readAllLines(Path.of(cmd.getOptionStrict("feeder-station-ids-path")))
						.stream().map(String::trim).filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
			}

			options.useHubRule = Boolean.parseBoolean(cmd.getOption("use-hub-rule").orElse("true"));
			options.surcharge_CHF = Double.parseDouble(cmd.getOption("surcharge-chf").orElse("0.0"));
			options.maxWait_min = Double.parseDouble(cmd.getOption("max-wait-min").orElse("15"));
			options.alpha = Double.parseDouble(cmd.getOption("alpha").orElse("1.5"));
			options.beta_min = Double.parseDouble(cmd.getOption("beta-min").orElse("10"));
			options.maxWalk_m = Double.parseDouble(cmd.getOption("max-walk-m").orElse("550"));
			options.stopDuration_s = Double.parseDouble(cmd.getOption("stop-duration-s").orElse("60"));
			options.drtThreads = Integer.parseInt(cmd.getOption("drt-threads").orElse("8"));
			options.delayShare = Double.parseDouble(cmd.getOption("delay-share").orElse("0.5"));
			options.alpha_u = Double.parseDouble(cmd.getOption("shuttle-constant").orElse("0.0"));
			options.valueStationWait = Boolean.parseBoolean(cmd.getOption("value-station-wait").orElse("true"));
			options.valueTransfer = Boolean.parseBoolean(cmd.getOption("value-transfer").orElse("true"));
		}

		if (cmd.hasOption("sample-size")) {
			options.sampleSize = Double.parseDouble(cmd.getOptionStrict("sample-size"));
		}

		// Load the config the way RunSimulation does, so all config groups get their proper types
		SwitzerlandConfigurator configurator = new SwitzerlandConfigurator(cmd);
		Config config = ConfigUtils.loadConfig(inputConfigPath.toString(), new SampledTransitDwellConfigGroup());
		configurator.updateConfig(config);

		adapt(config, options);

		cmd.applyConfiguration(config);
		ConfigUtils.writeConfig(config, outputConfigPath.toString());
		logger.info("Wrote " + outputConfigPath);
	}

	public static void adapt(Config config, Options options) {
		adaptBase(config, options);

		if (options.shuttle) {
			addShuttle(config, options);

			if (!options.feederStationIds.isEmpty()) {
				addFeeder(config, options);
			}

			addShuttleConfigGroup(config, options);
		}
	}

	/** Settings shared by the reference run and the shuttle runs. */
	static void adaptBase(Config config, Options options) {
		// No calibration during the run
		NetworkCalibrationConfigGroup.getOrCreate(config).setCalibrate("");
		AlphaCalibratorConfig.getOrCreate(config).setActivate(false);

		if (config.getModules().containsKey(CalibrationConfigGroup.GROUP_NAME)) {
			CalibrationConfigGroup calibrationConfig = CalibrationConfigGroup.getOrCreate(config);
			calibrationConfig.setActivated(false);
			calibrationConfig.setRunCalibration(false);
		}

		// Sample size (Nicolai 2012, as in RunAdaptConfig): storage capacity scales with the power 0.75
		if (options.sampleSize != null) {
			double sampleSize = options.sampleSize;
			config.qsim().setFlowCapFactor(sampleSize);
			config.qsim().setStorageCapFactor(Math.pow(sampleSize, 0.75));
			EqasimConfigGroup.get(config).setSampleSize(sampleSize);
		}

		// Simulated time as AdaptConfigForDrt sets it for DRT, so that both kinds of run are equal here too
		config.qsim().setStartTime(0.0);
		config.qsim().setSimStarttimeInterpretation(QSimConfigGroup.StarttimeInterpretation.onlyUseStarttime);
		config.qsim().setEndTime(Time.parseTime("30:00:00"));
		config.qsim().setSimEndtimeInterpretation(QSimConfigGroup.EndtimeInterpretation.onlyUseEndtime);
	}

	/** The DRT service: eqasim's defaults, then our stops and service promise. */
	static void addShuttle(Config config, Options options) {
		String mode = new ShuttleConfigGroup().mode;

		AdaptConfigForDrt.adapt(config, //
				Map.of(mode, options.fleetPath), //
				Map.of(mode, DrtConfigGroup.OperationalScheme.stopbased.toString()), //
				Map.of(mode, ShuttleUtilityEstimator.NAME), //
				Map.of(mode, ShuttleCostModel.NAME), //
				Map.of(mode, "true"), // no shuttle trips outside the service hours of the fleet file
				"30:00:00", //
				ShuttleModeAvailability.NAME);

		DrtConfigGroup drtConfig = MultiModeDrtConfigGroup.get(config).getModalElements().stream()
				.filter(c -> c.getMode().equals(mode)).findFirst().orElseThrow();

		drtConfig.setTransitStopFile(options.stopsPath);
		drtConfig.setStopDuration(options.stopDuration_s);

		// MATSim's default is the number of cores of the machine that writes the config (128 on Piora's login
		// node), and a run stops at the start if it is higher than the cores of the job. Fixed instead: 8, the
		// value the main runs f2-f8 had (their configs were written inside a Slurm job with 8 cores).
		drtConfig.setNumberOfThreads(options.drtThreads);

		// AdaptConfigForDrt created the default constraint set; alpha and beta exist only in this implementation
		DrtOptimizationConstraintsSetImpl constraints = (DrtOptimizationConstraintsSetImpl) drtConfig
				.addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet();
		constraints.setMaxWaitTime(options.maxWait_min * 60.0);
		constraints.setMaxTravelTimeAlpha(options.alpha);
		constraints.setMaxTravelTimeBeta(options.beta_min * 60.0);
		constraints.setMaxWalkDistance(options.maxWalk_m);
		constraints.setRejectRequestIfMaxWaitOrTravelTimeViolated(true);

		addTripConstraint(config, ShuttleConstraint.NAME);
	}

	/**
	 * The feeder mode: shuttle to or from one of the given railway stations, train for the rest.
	 *
	 * <p>eqasim's feeder finds its transfer stops by transit mode and by ID and uses both lists together. An empty
	 * mode list would mean "all stops", so the mode list names a mode no transit route has, and only the given
	 * stations remain.
	 *
	 * <p>eqasim's own feeder analysis (eqasim_feeder_drt_trips.csv) is switched off. It reads the train part
	 * from transit events that only eqasim's simple PT engine writes. The Swiss scenario simulates PT with the
	 * SBB engine, so the analysis finds no train between the two shuttle legs of a trip and stops the run.
	 * Feeder trips are evaluated from the legs file instead (routing mode "shuttle_feeder").
	 */
	static void addFeeder(Config config, Options options) {
		ShuttleConfigGroup defaults = new ShuttleConfigGroup();

		AdaptConfigForFeederDrt.adapt(config, //
				Map.of(defaults.feederMode, TransportMode.pt), //
				Map.of(defaults.feederMode, defaults.mode), //
				Map.of(defaults.feederMode, EqasimFeederDrtModeChoiceModule.FEEDER_DRT_ESTIMATOR_NAME), //
				Map.of(defaults.feederMode, NO_TRANSIT_MODE), //
				Map.of(defaults.feederMode, String.join(",", options.feederStationIds)), //
				ShuttleModeAvailability.NAME);

		MultiModeFeederDrtConfigGroup feederConfig = (MultiModeFeederDrtConfigGroup) config.getModules()
				.get(MultiModeFeederDrtConfigGroup.GROUP_NAME);
		feederConfig.performAnalysis = false;
	}

	static void addShuttleConfigGroup(Config config, Options options) {
		ShuttleConfigGroup shuttleConfig = new ShuttleConfigGroup();
		shuttleConfig.useHubRule = options.useHubRule;
		shuttleConfig.surcharge_CHF = options.surcharge_CHF;
		shuttleConfig.delayShare = options.delayShare;
		shuttleConfig.alpha_u = options.alpha_u;
		shuttleConfig.valueStationWait = options.valueStationWait;
		shuttleConfig.valueTransfer = options.valueTransfer;

		if (options.feederStationIds.isEmpty()) {
			shuttleConfig.feederMode = ""; // no feeder mode in this run
		}

		config.addModule(shuttleConfig);
	}

	private static void addTripConstraint(Config config, String constraint) {
		DiscreteModeChoiceConfigGroup dmcConfig = DiscreteModeChoiceConfigGroup.getOrCreate(config);
		Set<String> constraints = new HashSet<>(dmcConfig.getTripConstraints());
		constraints.add(constraint);
		dmcConfig.setTripConstraints(constraints);
	}

	private static String relative(Path folder, String path) {
		return folder.relativize(Path.of(path).toAbsolutePath().normalize()).toString();
	}
}

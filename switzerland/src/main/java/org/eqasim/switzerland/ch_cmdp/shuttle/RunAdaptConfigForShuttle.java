package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
 * Writes the config of one run: a reference run (--shuttle false) or a run with one or more shuttle services.
 *
 * <p>Every run gets the same base settings, so that the shuttles are the only difference between a reference and a
 * shuttle run:
 * <ul>
 * <li>No calibration during the run: the calibrated values in the scenario stay fixed (network calibration stays
 * active, because it applies the calibrated road capacities, penalties and speeds, but updates nothing).</li>
 * <li>Optional sample size (--sample-size, e.g. 1.0 for a population cloned to 100%): road capacities and the
 * eqasim sample size follow it. Transit vehicles are scaled with RunSimulation's --samplingRateForPT.</li>
 * <li>The simulation runs from 00:00 to 30:00 regardless of when the last agent arrives (DRT needs this).</li>
 * <li>Optional waiting rule (--wait-rule-min, and --wait-rule-transfer-min for transfers, default the same): public
 * transport connections that wait longer before the first vehicle or at a transfer are not offered
 * ({@link WaitRuleConfigGroup}).</li>
 * </ul>
 *
 * <p>Shuttle services: without --services, one service with the modes "shuttle" and "shuttle_feeder" (the first
 * Entre-deux-Lacs runs). With --services a,b, one service per name, with the modes "shuttle_a" and
 * "shuttle_a_feeder"; every per-service option then takes either one value for all services or one value per
 * service, comma-separated in the order of --services (for --feeder-station-ids-path, "none" = no feeder mode; the
 * file lists stop IDs one per line or comma-separated).
 * Per service it adds:
 * <ul>
 * <li>the DRT service: stop-based, its stops and fleet, the service promise (maximum wait, maximum travel time alpha
 * * direct + beta, rejection if violated), stop duration and walking distance; service hours from the fleet file
 * (eqasim's leg time constraint, for shuttle-only and feeder trips);</li>
 * <li>the feeder mode (shuttle to or from the given railway platforms, then public transport), if a file with the
 * platforms' stop IDs is given;</li>
 * <li>a "service" parameter set in the "shuttle" config group: hub rule, fares, surcharge, delay share, constant
 * (--shuttle-constant), station wait and transfer valuation.</li>
 * </ul>
 *
 * <p>Paths of new input files are written relative to the output config, which must be in the same folder as the
 * input config (so that the scenario's other relative paths still work). Any other config value can be set with
 * --config:module.param value, e.g. --config:controller.lastIteration 60.
 */
public class RunAdaptConfigForShuttle {
	private static final Logger logger = LogManager.getLogger(RunAdaptConfigForShuttle.class);

	/** Mode of the transit routes the feeder may NOT use for its by-mode stop search, see addFeeders. */
	static final String NO_TRANSIT_MODE = "none";

	/** Settings of one shuttle service. */
	public static class ServiceOptions {
		public String name = "shuttle";
		public String mode = "shuttle";
		public String feederMode = "shuttle_feeder";
		public String fleetPath; // relative to the config
		public String stopsPath; // relative to the config
		public List<String> feederStationIds = List.of(); // empty: no feeder mode
		public boolean useHubRule = true;
		public boolean zoneFares = true;
		public double surcharge_CHF = 0.0;
		public double maxWait_min = 15.0;
		public double alpha = 1.5;
		public double beta_min = 10.0;
		public double maxWalk_m = 550.0;
		public double stopDuration_s = 60.0;
		public double delayShare = 0.5;
		public double alpha_u = 0.0; // shuttle constant, see ShuttleServiceConfigGroup
		public boolean valueStationWait = true;
		public boolean valueTransfer = true;
	}

	public static class Options {
		public boolean shuttle = true;
		public List<ServiceOptions> services = new ArrayList<>();
		public int drtThreads = 8; // see addShuttles
		public Double sampleSize = null; // null: keep the config's
		public Double waitRuleFirst_min = null; // null: no waiting rule
		public Double waitRuleTransfer_min = null; // null: same as the first wait
	}

	static final List<String> SERVICE_OPTIONS = List.of("fleet-path", "stops-path", "feeder-station-ids-path",
			"use-hub-rule", "zone-fares", "surcharge-chf", "max-wait-min", "alpha", "beta-min", "max-walk-m",
			"stop-duration-s", "delay-share", "shuttle-constant", "value-station-wait", "value-transfer");

	public static void main(String[] args) throws ConfigurationException, IOException {
		List<String> allowed = new ArrayList<>(SERVICE_OPTIONS);
		allowed.addAll(List.of("shuttle", "services", "drt-threads", "sample-size", "wait-rule-min",
				"wait-rule-transfer-min"));

		CommandLine cmd = new CommandLine.Builder(args) //
				.requireOptions("input-config-path", "output-config-path") //
				.allowOptions(allowed.toArray(String[]::new)) //
				.build();

		Path inputConfigPath = Path.of(cmd.getOptionStrict("input-config-path")).toAbsolutePath().normalize();
		Path outputConfigPath = Path.of(cmd.getOptionStrict("output-config-path")).toAbsolutePath().normalize();

		if (!inputConfigPath.getParent().equals(outputConfigPath.getParent())) {
			throw new IllegalArgumentException("The output config must be in the same folder as the input config");
		}

		Options options = parseOptions(cmd, outputConfigPath.getParent());

		// Load the config the way RunSimulation does, so all config groups get their proper types
		SwitzerlandConfigurator configurator = new SwitzerlandConfigurator(cmd);
		Config config = ConfigUtils.loadConfig(inputConfigPath.toString(), new SampledTransitDwellConfigGroup());
		configurator.updateConfig(config);

		adapt(config, options);

		cmd.applyConfiguration(config);
		ConfigUtils.writeConfig(config, outputConfigPath.toString());
		logger.info("Wrote " + outputConfigPath);
	}

	static Options parseOptions(CommandLine cmd, Path folder) throws ConfigurationException, IOException {
		Options options = new Options();
		options.shuttle = Boolean.parseBoolean(cmd.getOption("shuttle").orElse("true"));
		options.drtThreads = Integer.parseInt(cmd.getOption("drt-threads").orElse("8"));

		if (cmd.hasOption("sample-size")) {
			options.sampleSize = Double.parseDouble(cmd.getOptionStrict("sample-size"));
		}

		if (cmd.hasOption("wait-rule-min")) {
			options.waitRuleFirst_min = Double.parseDouble(cmd.getOptionStrict("wait-rule-min"));
			options.waitRuleTransfer_min = Double.parseDouble(
					cmd.getOption("wait-rule-transfer-min").orElse(cmd.getOptionStrict("wait-rule-min")));
		}

		if (!options.shuttle) {
			return options;
		}

		List<String> names = cmd.hasOption("services") ? List.of(cmd.getOptionStrict("services").split(","))
				: List.of("");

		Map<String, List<String>> values = new LinkedHashMap<>();
		for (String option : SERVICE_OPTIONS) {
			if (cmd.hasOption(option)) {
				List<String> list = List.of(cmd.getOptionStrict(option).split(",", -1));
				if (list.size() != 1 && list.size() != names.size()) {
					throw new IllegalArgumentException("--" + option + " needs one value or one per service ("
							+ names.size() + ")");
				}
				values.put(option, list);
			}
		}

		for (int i = 0; i < names.size(); i++) {
			ServiceOptions service = new ServiceOptions();
			String name = names.get(i).trim();

			if (!name.isEmpty()) {
				if (!name.matches("[a-z0-9]+")) {
					throw new IllegalArgumentException("Service names use lower-case letters and digits only: " + name);
				}
				service.name = name;
				service.mode = "shuttle_" + name;
				service.feederMode = "shuttle_" + name + "_feeder";
			}

			final int index = i;
			java.util.function.Function<String, String> value = option -> {
				List<String> list = values.get(option);
				return list == null ? null : list.get(list.size() == 1 ? 0 : index).trim();
			};

			if (value.apply("fleet-path") == null || value.apply("stops-path") == null) {
				throw new IllegalArgumentException("Every shuttle service needs --fleet-path and --stops-path");
			}

			service.fleetPath = relative(folder, value.apply("fleet-path"));
			service.stopsPath = relative(folder, value.apply("stops-path"));

			String feederIds = value.apply("feeder-station-ids-path");
			if (feederIds != null && !feederIds.isEmpty() && !feederIds.equals("none")) {
				service.feederStationIds = readStationIds(Path.of(feederIds));
			}

			if (value.apply("use-hub-rule") != null) service.useHubRule = Boolean.parseBoolean(value.apply("use-hub-rule"));
			if (value.apply("zone-fares") != null) service.zoneFares = Boolean.parseBoolean(value.apply("zone-fares"));
			if (value.apply("surcharge-chf") != null) service.surcharge_CHF = Double.parseDouble(value.apply("surcharge-chf"));
			if (value.apply("max-wait-min") != null) service.maxWait_min = Double.parseDouble(value.apply("max-wait-min"));
			if (value.apply("alpha") != null) service.alpha = Double.parseDouble(value.apply("alpha"));
			if (value.apply("beta-min") != null) service.beta_min = Double.parseDouble(value.apply("beta-min"));
			if (value.apply("max-walk-m") != null) service.maxWalk_m = Double.parseDouble(value.apply("max-walk-m"));
			if (value.apply("stop-duration-s") != null) service.stopDuration_s = Double.parseDouble(value.apply("stop-duration-s"));
			if (value.apply("delay-share") != null) service.delayShare = Double.parseDouble(value.apply("delay-share"));
			if (value.apply("shuttle-constant") != null) service.alpha_u = Double.parseDouble(value.apply("shuttle-constant"));
			if (value.apply("value-station-wait") != null) service.valueStationWait = Boolean.parseBoolean(value.apply("value-station-wait"));
			if (value.apply("value-transfer") != null) service.valueTransfer = Boolean.parseBoolean(value.apply("value-transfer"));

			options.services.add(service);
		}

		return options;
	}

	public static void adapt(Config config, Options options) {
		adaptBase(config, options);

		if (options.shuttle) {
			if (options.services.isEmpty()) {
				throw new IllegalArgumentException("A shuttle run needs at least one service");
			}

			addShuttles(config, options);

			if (options.services.stream().anyMatch(s -> !s.feederStationIds.isEmpty())) {
				addFeeders(config, options);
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

		// Waiting rule, in reference and shuttle runs alike
		if (options.waitRuleFirst_min != null) {
			WaitRuleConfigGroup waitRule = new WaitRuleConfigGroup();
			waitRule.maxFirstWait_min = options.waitRuleFirst_min;
			waitRule.maxTransferWait_min = options.waitRuleTransfer_min == null ? options.waitRuleFirst_min
					: options.waitRuleTransfer_min;
			config.addModule(waitRule);
			addTripConstraint(config, WaitRuleConstraint.NAME);
		}
	}

	/** The DRT services: eqasim's defaults, then each service's stops and service promise. */
	static void addShuttles(Config config, Options options) {
		Map<String, String> fleets = new LinkedHashMap<>();
		Map<String, String> schemes = new LinkedHashMap<>();
		Map<String, String> estimators = new LinkedHashMap<>();
		Map<String, String> costModels = new LinkedHashMap<>();
		Map<String, String> legTimeConstraints = new LinkedHashMap<>();

		for (ServiceOptions service : options.services) {
			fleets.put(service.mode, service.fleetPath);
			schemes.put(service.mode, DrtConfigGroup.OperationalScheme.stopbased.toString());
			estimators.put(service.mode, ShuttleUtilityEstimator.NAME);
			costModels.put(service.mode, ShuttleCostModel.NAME);
			legTimeConstraints.put(service.mode, "true"); // no shuttle trips outside the service hours of the fleet
		}

		AdaptConfigForDrt.adapt(config, fleets, schemes, estimators, costModels, legTimeConstraints, "30:00:00",
				ShuttleModeAvailability.NAME);

		for (ServiceOptions service : options.services) {
			DrtConfigGroup drtConfig = MultiModeDrtConfigGroup.get(config).getModalElements().stream()
					.filter(c -> c.getMode().equals(service.mode)).findFirst().orElseThrow();

			drtConfig.setTransitStopFile(service.stopsPath);
			drtConfig.setStopDuration(service.stopDuration_s);

			// MATSim's default is the number of cores of the machine that writes the config (128 on Piora's login
			// node), and a run stops at the start if it is higher than the cores of the job. Fixed instead: 8, the
			// value the main runs f2-f8 had (their configs were written inside a Slurm job with 8 cores).
			drtConfig.setNumberOfThreads(options.drtThreads);

			// AdaptConfigForDrt created the default constraint set; alpha and beta exist only in this implementation
			DrtOptimizationConstraintsSetImpl constraints = (DrtOptimizationConstraintsSetImpl) drtConfig
					.addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet();
			constraints.setMaxWaitTime(service.maxWait_min * 60.0);
			constraints.setMaxTravelTimeAlpha(service.alpha);
			constraints.setMaxTravelTimeBeta(service.beta_min * 60.0);
			constraints.setMaxWalkDistance(service.maxWalk_m);
			constraints.setRejectRequestIfMaxWaitOrTravelTimeViolated(true);
		}

		addTripConstraint(config, ShuttleConstraint.NAME);
	}

	/**
	 * The feeder modes: shuttle to or from one of the service's railway platforms, public transport for the rest.
	 *
	 * <p>eqasim's feeder finds its transfer stops by transit mode and by ID and uses both lists together. An empty
	 * mode list would mean "all stops", so the mode list names a mode no transit route has, and only the given
	 * platforms remain.
	 *
	 * <p>eqasim's own feeder analysis (eqasim_feeder_drt_trips.csv) is switched off. It reads the train part
	 * from transit events that only eqasim's simple PT engine writes. The Swiss scenario simulates PT with the
	 * SBB engine, so the analysis finds no train between the two shuttle legs of a trip and stops the run.
	 * Feeder trips are evaluated from the legs file instead (routing mode = the feeder mode).
	 */
	static void addFeeders(Config config, Options options) {
		Map<String, String> ptModes = new LinkedHashMap<>();
		Map<String, String> drtModes = new LinkedHashMap<>();
		Map<String, String> estimators = new LinkedHashMap<>();
		Map<String, String> stopModes = new LinkedHashMap<>();
		Map<String, String> stopIds = new LinkedHashMap<>();

		for (ServiceOptions service : options.services) {
			if (service.feederStationIds.isEmpty()) {
				continue;
			}
			ptModes.put(service.feederMode, TransportMode.pt);
			drtModes.put(service.feederMode, service.mode);
			estimators.put(service.feederMode, EqasimFeederDrtModeChoiceModule.FEEDER_DRT_ESTIMATOR_NAME);
			stopModes.put(service.feederMode, NO_TRANSIT_MODE);
			stopIds.put(service.feederMode, String.join(",", service.feederStationIds));
		}

		AdaptConfigForFeederDrt.adapt(config, ptModes, drtModes, estimators, stopModes, stopIds,
				ShuttleModeAvailability.NAME);

		MultiModeFeederDrtConfigGroup feederConfig = (MultiModeFeederDrtConfigGroup) config.getModules()
				.get(MultiModeFeederDrtConfigGroup.GROUP_NAME);
		feederConfig.performAnalysis = false;
	}

	static void addShuttleConfigGroup(Config config, Options options) {
		ShuttleConfigGroup shuttleConfig = new ShuttleConfigGroup();

		for (ServiceOptions service : options.services) {
			ShuttleServiceConfigGroup serviceConfig = new ShuttleServiceConfigGroup();
			serviceConfig.name = service.name;
			serviceConfig.mode = service.mode;
			serviceConfig.feederMode = service.feederStationIds.isEmpty() ? "" : service.feederMode;
			serviceConfig.useHubRule = service.useHubRule;
			serviceConfig.zoneFares = service.zoneFares;
			serviceConfig.surcharge_CHF = service.surcharge_CHF;
			serviceConfig.delayShare = service.delayShare;
			serviceConfig.alpha_u = service.alpha_u;
			serviceConfig.valueStationWait = service.valueStationWait;
			serviceConfig.valueTransfer = service.valueTransfer;
			shuttleConfig.addService(serviceConfig);
		}

		config.addModule(shuttleConfig);
	}

	private static void addTripConstraint(Config config, String constraint) {
		DiscreteModeChoiceConfigGroup dmcConfig = DiscreteModeChoiceConfigGroup.getOrCreate(config);
		Set<String> constraints = new HashSet<>(dmcConfig.getTripConstraints());
		constraints.add(constraint);
		dmcConfig.setTripConstraints(constraints);
	}

	/** Stop IDs, one per line or comma-separated (Le Locle's file); lines starting with # are comments. */
	static List<String> readStationIds(Path path) throws IOException {
		return Files.readAllLines(path).stream().map(String::trim).filter(line -> !line.startsWith("#"))
				.flatMap(line -> List.of(line.split(",")).stream()).map(String::trim).filter(id -> !id.isEmpty())
				.toList();
	}

	private static String relative(Path folder, String path) {
		return folder.relativize(Path.of(path).toAbsolutePath().normalize()).toString();
	}
}

package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eqasim.switzerland.ch_cmdp.SwitzerlandConfigurator;
import org.eqasim.switzerland.ch_cmdp.transit_dwell.SampledTransitDwellConfigGroup;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.population.Person;
import org.matsim.core.config.CommandLine;
import org.matsim.core.config.CommandLine.ConfigurationException;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigGroup;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.io.PopulationReader;
import org.matsim.core.population.io.PopulationWriter;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.households.HouseholdsReaderV10;
import org.matsim.households.HouseholdsWriterV10;
import org.matsim.vehicles.MatsimVehicleReader;
import org.matsim.vehicles.MatsimVehicleWriter;

/**
 * Clones the agents of a scenario (see {@link AgentCloner}) and writes a config that uses the clones.
 *
 * <p>Reads an agents, a households and a vehicles file: by default the ones named in the input config, or the ones
 * given with --plans-path, --households-path and --vehicles-path. Our runs start from the baseline's outputs
 * (course team, 8 December 2026), so on Piora these options name the baseline's output_plans,
 * output_households and output_vehicles files. Paths given on the command line are relative to the working
 * folder.
 *
 * <p>Writes the three files again, with only the selected plan per agent and the copies added, into the folder
 * of the output config, named prefix + original file name (e.g. cloned_output_plans.xml.gz). The output config
 * is the input config with these three file names replaced and nothing else changed: in particular it keeps the
 * input road network, whose calibrated speed factors the network calibration applies when the run starts. The
 * output config must be in the same folder as the input config (the configs name other files by relative
 * paths). Sample size and capacities are not changed here: RunAdaptConfigForShuttle --sample-size does that.
 *
 * <p>Factor 1 makes no copies: the files are only rewritten with one plan per agent (the 10% timing run).
 *
 * <p>Example (baseline outputs, 10% sample to 100%): --input-config-path neuchatel_config.xml
 * --output-config-path config_cloned.xml --factor 10 --max-shift-min 10 --seed 1 --plans-path
 * /path/to/baseline/output_plans.xml.gz --households-path ... --vehicles-path ...
 *
 * <p>The agents and households files hold personal data: this tool is run by the user, on the cluster.
 */
public class RunCloneAgents {
	private static final Logger logger = LogManager.getLogger(RunCloneAgents.class);

	public static void main(String[] args) throws ConfigurationException, IOException, URISyntaxException {
		CommandLine cmd = new CommandLine.Builder(args) //
				.requireOptions("input-config-path", "output-config-path", "factor") //
				.allowOptions("max-shift-min", "seed", "prefix", "plans-path", "households-path", "vehicles-path") //
				.build();

		Path inputConfigPath = Path.of(cmd.getOptionStrict("input-config-path")).toAbsolutePath().normalize();
		Path outputConfigPath = Path.of(cmd.getOptionStrict("output-config-path")).toAbsolutePath().normalize();

		if (!inputConfigPath.getParent().equals(outputConfigPath.getParent())) {
			throw new IllegalArgumentException("The output config must be in the same folder as the input config");
		}

		double factor = Double.parseDouble(cmd.getOptionStrict("factor"));
		double maxShift_s = 60.0 * Double.parseDouble(cmd.getOption("max-shift-min").orElse("10"));
		long seed = Long.parseLong(cmd.getOption("seed").orElse("1"));
		String prefix = cmd.getOption("prefix").orElse("cloned_");

		if (prefix.isEmpty()) {
			throw new IllegalArgumentException("The prefix must not be empty (the input files would be overwritten)");
		}

		SwitzerlandConfigurator configurator = new SwitzerlandConfigurator(cmd);
		Config config = ConfigUtils.loadConfig(inputConfigPath.toString(), new SampledTransitDwellConfigGroup());
		configurator.updateConfig(config);

		URL agentsUrl = inputFile(cmd.getOption("plans-path"),
				() -> config.plans().getInputFileURL(config.getContext()));
		URL householdsUrl = inputFile(cmd.getOption("households-path"),
				() -> config.households().getInputFileURL(config.getContext()));
		URL vehiclesUrl = inputFile(cmd.getOption("vehicles-path"),
				() -> ConfigGroup.getInputFileURL(config.getContext(), config.vehicles().getVehiclesFile()));

		logger.info("Agents: " + agentsUrl);
		logger.info("Households: " + householdsUrl);
		logger.info("Vehicles: " + vehiclesUrl);

		// Read only these three files (no network, no transit), with the default route types
		Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		new PopulationReader(scenario).parse(agentsUrl);
		new HouseholdsReaderV10(scenario.getHouseholds()).parse(householdsUrl);
		new MatsimVehicleReader(scenario.getVehicles()).readURL(vehiclesUrl);

		int persons = scenario.getPopulation().getPersons().size();
		int households = scenario.getHouseholds().getHouseholds().size();
		int vehicles = scenario.getVehicles().getVehicles().size();
		logger.info("Agents by subpopulation (before cloning): " + countBySubpopulation(scenario));
		logger.info(String.format("Agents flagged by the cross-border calibration: removed=true %d, cloned=true %d "
				+ "(expected 0 and 0: it was off in the baseline; the flags are inert without it)",
				countFlag(scenario, CROSS_BORDER_REMOVED), countFlag(scenario, CROSS_BORDER_CLONED)));

		AgentCloner cloner = new AgentCloner(scenario.getPopulation(), scenario.getHouseholds(),
				scenario.getVehicles(), maxShift_s, seed);
		cloner.run(factor);

		logger.info(String.format("Non-selected plans removed: %d", cloner.getRemovedPlans()));
		logger.info(String.format("Factor %.2f: agents %d -> %d, households %d -> %d, vehicles %d -> %d", factor,
				persons, scenario.getPopulation().getPersons().size(), households,
				scenario.getHouseholds().getHouseholds().size(), vehicles, scenario.getVehicles().getVehicles().size()));
		logger.info("Agents by subpopulation (after cloning): " + countBySubpopulation(scenario));

		Path folder = outputConfigPath.getParent();
		Path agentsOut = outputFile(folder, agentsUrl, prefix);
		Path householdsOut = outputFile(folder, householdsUrl, prefix);
		Path vehiclesOut = outputFile(folder, vehiclesUrl, prefix);

		new PopulationWriter(scenario.getPopulation()).write(agentsOut.toString());
		new HouseholdsWriterV10(scenario.getHouseholds()).writeFile(householdsOut.toString());
		new MatsimVehicleWriter(scenario.getVehicles()).writeFile(vehiclesOut.toString());

		config.plans().setInputFile(folder.relativize(agentsOut).toString());
		config.households().setInputFile(folder.relativize(householdsOut).toString());
		config.vehicles().setVehiclesFile(folder.relativize(vehiclesOut).toString());
		ConfigUtils.writeConfig(config, outputConfigPath.toString());
		logger.info("Wrote " + outputConfigPath);
	}

	interface UrlSupplier {
		URL get() throws IOException;
	}

	/** The file given on the command line (must exist), else the one named in the config. */
	static URL inputFile(Optional<String> path, UrlSupplier fromConfig) throws IOException {
		if (path.isPresent()) {
			Path file = Path.of(path.get()).toAbsolutePath().normalize();

			if (!Files.isRegularFile(file)) {
				throw new IllegalArgumentException("File not found: " + file);
			}

			return file.toUri().toURL();
		}

		return fromConfig.get();
	}

	/** prefix + file name, in the output config's folder; never one of the input files. */
	static Path outputFile(Path folder, URL input, String prefix) throws URISyntaxException {
		Path inputPath = Path.of(input.toURI()).toAbsolutePath().normalize();
		Path outputPath = folder.resolve(prefix + inputPath.getFileName()).toAbsolutePath().normalize();

		if (outputPath.equals(inputPath)) {
			throw new IllegalArgumentException("Output file would overwrite its input: " + inputPath);
		}

		return outputPath;
	}

	/**
	 * Person attributes set by eqasim's cross-border volume calibration (CrossBorderState): "removed" on agents
	 * whose cross-border travel it took out, "cloned" on the copies it made (ids ending in _cbexpand + number). It
	 * was off in the baseline (calibrateCrossBorder = false) and is off in our runs. Nothing else reads these
	 * attributes, and which agents are removed is kept only in memory during a calibrated run, so a flagged agent
	 * would simply be simulated with the plan it has in the file, and its copies like any other agent.
	 */
	static final String CROSS_BORDER_REMOVED = "removed";
	static final String CROSS_BORDER_CLONED = "cloned";

	static int countFlag(Scenario scenario, String attribute) {
		int count = 0;

		for (Person person : scenario.getPopulation().getPersons().values()) {
			if (Boolean.TRUE.equals(person.getAttributes().getAttribute(attribute))) {
				count++;
			}
		}

		return count;
	}

	private static Map<String, Integer> countBySubpopulation(Scenario scenario) {
		Map<String, Integer> counts = new TreeMap<>();

		for (Person person : scenario.getPopulation().getPersons().values()) {
			String subpopulation = PopulationUtils.getSubpopulation(person);
			counts.merge(subpopulation == null ? "(none)" : subpopulation, 1, Integer::sum);
		}

		return counts;
	}
}

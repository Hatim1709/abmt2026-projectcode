package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Path;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.population.Person;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.population.io.PopulationReader;
import org.matsim.core.population.io.PopulationWriter;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.households.HouseholdsReaderV10;
import org.matsim.households.HouseholdsWriterV10;
import org.matsim.vehicles.MatsimVehicleWriter;

/**
 * The cloning tool reads the baseline's output files given on the command line (not the input files the config
 * names), writes the clones next to the output config and points the output config to them, leaving every other
 * file of the config (the input network in particular) as it was.
 */
public class TestRunCloneAgents {
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	/** Config naming input files that do not exist, and a "baseline output" folder with the made-up scenario. */
	private Path setUp() throws Exception {
		Path root = folder.getRoot().toPath();

		Config config = ConfigUtils.createConfig();
		config.plans().setInputFile("input_agents.xml.gz");
		config.households().setInputFile("input_homes.xml.gz");
		config.vehicles().setVehiclesFile("input_vehicles.xml.gz");
		config.network().setInputFile("input_network.xml.gz");
		ConfigUtils.writeConfig(config, root.resolve("config.xml").toString());

		Scenario scenario = TestAgentCloner.createScenario();
		TestAgentCloner.addSelectedSecondPlan(scenario);

		File baseline = folder.newFolder("baseline");
		new PopulationWriter(scenario.getPopulation()).write(new File(baseline, "agents_out.xml.gz").toString());
		new HouseholdsWriterV10(scenario.getHouseholds()).writeFile(new File(baseline, "homes_out.xml.gz").toString());
		new MatsimVehicleWriter(scenario.getVehicles()).writeFile(new File(baseline, "vehicles_out.xml.gz").toString());
		return root;
	}

	private static void run(Path root, String factor, String output, String prefix) throws Exception {
		RunCloneAgents.main(new String[] { //
				"--input-config-path", root.resolve("config.xml").toString(), //
				"--output-config-path", root.resolve(output).toString(), //
				"--factor", factor, "--prefix", prefix, //
				"--plans-path", root.resolve("baseline/agents_out.xml.gz").toString(), //
				"--households-path", root.resolve("baseline/homes_out.xml.gz").toString(), //
				"--vehicles-path", root.resolve("baseline/vehicles_out.xml.gz").toString() });
	}

	@Test
	public void testFromBaselineOutputs() throws Exception {
		Path root = setUp();
		run(root, "2", "config_cloned.xml", "cloned_");

		// The output config names the clones, relative to itself; the network stays the input network
		Config written = ConfigUtils.loadConfig(root.resolve("config_cloned.xml").toString());
		assertEquals("cloned_agents_out.xml.gz", written.plans().getInputFile());
		assertEquals("cloned_homes_out.xml.gz", written.households().getInputFile());
		assertEquals("cloned_vehicles_out.xml.gz", written.vehicles().getVehiclesFile());
		assertEquals("input_network.xml.gz", written.network().getInputFile());

		// Clones are next to the config, not in the baseline folder
		for (String name : new String[] { "cloned_agents_out.xml.gz", "cloned_homes_out.xml.gz",
				"cloned_vehicles_out.xml.gz" }) {
			assertTrue(name, root.resolve(name).toFile().isFile());
			assertFalse(name, root.resolve("baseline").resolve(name).toFile().exists());
		}

		// Two of everything, one plan per agent, the car constant carried over to the copy
		Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		new PopulationReader(scenario).readFile(root.resolve("cloned_agents_out.xml.gz").toString());
		new HouseholdsReaderV10(scenario.getHouseholds()).readFile(root.resolve("cloned_homes_out.xml.gz").toString());
		assertEquals(6, scenario.getPopulation().getPersons().size());
		assertEquals(2, scenario.getHouseholds().getHouseholds().size());

		for (Person person : scenario.getPopulation().getPersons().values()) {
			assertEquals(person.getId().toString(), 1, person.getPlans().size());
		}

		Person copy = scenario.getPopulation().getPersons().get(Id.createPersonId("1101"));
		assertEquals(0.7, (Double) copy.getAttributes().getAttribute("carASC"), 0.0);
	}

	@Test
	public void testFactorOne() throws Exception {
		Path root = setUp();
		run(root, "1", "config_uncloned.xml", "uncloned_");

		Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
		new PopulationReader(scenario).readFile(root.resolve("uncloned_agents_out.xml.gz").toString());
		assertEquals(3, scenario.getPopulation().getPersons().size());
		assertEquals(1, scenario.getPopulation().getPersons().get(Id.createPersonId("101")).getPlans().size());
	}

	@Test
	public void testCrossBorderFlagsCounted() {
		Scenario scenario = TestAgentCloner.createScenario();
		Person freight = scenario.getPopulation().getPersons().get(Id.createPersonId("freight_1"));
		freight.getAttributes().putAttribute(RunCloneAgents.CROSS_BORDER_REMOVED, true);
		scenario.getPopulation().getPersons().get(Id.createPersonId("101")).getAttributes()
				.putAttribute(RunCloneAgents.CROSS_BORDER_REMOVED, false); // restored agents carry false

		assertEquals(1, RunCloneAgents.countFlag(scenario, RunCloneAgents.CROSS_BORDER_REMOVED));
		assertEquals(0, RunCloneAgents.countFlag(scenario, RunCloneAgents.CROSS_BORDER_CLONED));
	}

	@Test
	public void testMissingFile() throws Exception {
		Path root = setUp();
		assertThrows(IllegalArgumentException.class, () -> RunCloneAgents.main(new String[] { //
				"--input-config-path", root.resolve("config.xml").toString(), //
				"--output-config-path", root.resolve("config_cloned.xml").toString(), //
				"--factor", "2", "--plans-path", root.resolve("baseline/missing.xml.gz").toString() }));
	}
}

package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.Collection;
import java.util.List;

import org.eqasim.core.components.network_calibration.NetworkCalibrationConfigGroup;
import org.eqasim.core.simulation.modes.feeder_drt.config.FeederDrtConfigGroup;
import org.eqasim.core.simulation.modes.feeder_drt.config.MultiModeFeederDrtConfigGroup;
import org.eqasim.switzerland.ch_cmdp.SwitzerlandConfigurator;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSetImpl;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contribs.discrete_mode_choice.modules.config.DiscreteModeChoiceConfigGroup;
import org.matsim.core.config.CommandLine;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;

/** The config tool turns our design decisions into the right DRT, feeder and mode choice settings. */
public class TestRunAdaptConfigForShuttle {
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private Config createConfig() throws Exception {
		Files.writeString(new File(folder.getRoot(), "fleet.xml").toPath(), String.join("\n",
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
				"<!DOCTYPE vehicles SYSTEM \"http://matsim.org/files/dtd/dvrp_vehicles_v1.dtd\">", "<vehicles>",
				"<vehicle id=\"shuttle_1\" start_link=\"1\" t_0=\"18000.0\" t_1=\"88200.0\" capacity=\"8\"/>",
				"</vehicles>"));

		SwitzerlandConfigurator configurator = new SwitzerlandConfigurator(
				new CommandLine.Builder(new String[0]).build());
		Config config = ConfigUtils.createConfig();
		configurator.updateConfig(config);
		config.setContext(new File(folder.getRoot(), "config.xml").toURI().toURL());
		return config;
	}

	private static RunAdaptConfigForShuttle.Options shuttleOptions() {
		RunAdaptConfigForShuttle.Options options = new RunAdaptConfigForShuttle.Options();
		options.fleetPath = "fleet.xml";
		options.stopsPath = "stops.xml";
		options.feederStationIds = List.of("8504225:0:1.link:pt_8504225:0:1", "8504223:0:1.link:pt_8504223:0:1");
		options.sampleSize = 1.0;
		return options;
	}

	@Test
	public void testShuttle() throws Exception {
		Config config = createConfig();
		RunAdaptConfigForShuttle.adapt(config, shuttleOptions());

		DrtConfigGroup drt = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
		assertEquals("shuttle", drt.getMode());
		assertEquals(DrtConfigGroup.OperationalScheme.stopbased, drt.getOperationalScheme());
		assertEquals("stops.xml", drt.getTransitStopFile());
		assertEquals("fleet.xml", drt.getVehiclesFile());
		assertEquals(60.0, drt.getStopDuration(), 0.0);
		assertEquals(8, drt.getNumberOfThreads()); // not the cores of the machine that writes the config

		DrtOptimizationConstraintsSetImpl constraints = (DrtOptimizationConstraintsSetImpl) drt
				.addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet();
		assertEquals(900.0, constraints.getMaxWaitTime(), 0.0);
		assertEquals(1.5, constraints.getMaxTravelTimeAlpha(), 0.0);
		assertEquals(600.0, constraints.getMaxTravelTimeBeta(), 0.0);
		assertEquals(550.0, constraints.getMaxWalkDistance(), 0.0);
		assertTrue(constraints.isRejectRequestIfMaxWaitOrTravelTimeViolated());

		DiscreteModeChoiceConfigGroup dmc = DiscreteModeChoiceConfigGroup.getOrCreate(config);
		assertEquals(ShuttleModeAvailability.NAME, dmc.getModeAvailability());
		Collection<String> tripConstraints = dmc.getTripConstraints();
		for (String name : List.of(ShuttleConstraint.NAME, "DrtWalkConstraint", "FeederConstraint",
				"LegTimeConstraint")) {
			assertTrue(name, tripConstraints.contains(name));
		}

		MultiModeFeederDrtConfigGroup feederGroup = (MultiModeFeederDrtConfigGroup) config.getModules()
				.get(MultiModeFeederDrtConfigGroup.GROUP_NAME);
		assertFalse(feederGroup.performAnalysis); // needs eqasim's PT engine, see addFeeder
		FeederDrtConfigGroup feeder = feederGroup.getModalElements().iterator().next();
		assertEquals("shuttle_feeder", feeder.mode);
		assertEquals("shuttle", feeder.accessEgressModeName);
		assertEquals("pt", feeder.ptModeName);

		ShuttleConfigGroup shuttle = ShuttleConfigGroup.get(config);
		assertNotNull(shuttle);
		assertEquals("shuttle_feeder", shuttle.feederMode);
		assertEquals(0.0, shuttle.surcharge_CHF, 0.0);
		assertEquals(0.0, shuttle.alpha_u, 0.0);
		assertTrue(shuttle.valueStationWait);
		assertTrue(shuttle.valueTransfer);

		assertEquals(1.0, config.qsim().getFlowCapFactor(), 0.0);
		assertEquals(1.0, config.qsim().getStorageCapFactor(), 0.0);
		assertEquals("", NetworkCalibrationConfigGroup.getOrCreate(config).getCalibrate());
	}

	/** The calibration runs set the shuttle constant and may switch off the station wait and the transfer. */
	@Test
	public void testConstantStationWaitAndTransfer() throws Exception {
		Config config = createConfig();
		RunAdaptConfigForShuttle.Options options = shuttleOptions();
		options.alpha_u = -1.5;
		options.valueStationWait = false;
		options.valueTransfer = false;
		RunAdaptConfigForShuttle.adapt(config, options);

		ShuttleConfigGroup shuttle = ShuttleConfigGroup.get(config);
		assertEquals(-1.5, shuttle.alpha_u, 0.0);
		assertFalse(shuttle.valueStationWait);
		assertFalse(shuttle.valueTransfer);

		// the values survive writing and reading the config, as on Piora
		File file = new File(folder.getRoot(), "written.xml");
		ConfigUtils.writeConfig(config, file.toString());
		Config read = ConfigUtils.loadConfig(file.toString(), new ShuttleConfigGroup());
		assertEquals(-1.5, ShuttleConfigGroup.get(read).alpha_u, 0.0);
		assertFalse(ShuttleConfigGroup.get(read).valueStationWait);
		assertFalse(ShuttleConfigGroup.get(read).valueTransfer);
	}

	@Test
	public void testWithoutFeeder() throws Exception {
		Config config = createConfig();
		RunAdaptConfigForShuttle.Options options = shuttleOptions();
		options.feederStationIds = List.of();
		RunAdaptConfigForShuttle.adapt(config, options);

		assertFalse(config.getModules().containsKey(MultiModeFeederDrtConfigGroup.GROUP_NAME));
		assertEquals("", ShuttleConfigGroup.get(config).feederMode);
	}

	@Test
	public void testReference() throws Exception {
		Config config = createConfig();
		RunAdaptConfigForShuttle.Options options = new RunAdaptConfigForShuttle.Options();
		options.shuttle = false;
		options.sampleSize = 0.1;
		RunAdaptConfigForShuttle.adapt(config, options);

		assertFalse(config.getModules().containsKey(MultiModeDrtConfigGroup.GROUP_NAME));
		assertNull(ShuttleConfigGroup.get(config));
		assertEquals(0.1, config.qsim().getFlowCapFactor(), 0.0);
		assertEquals(Math.pow(0.1, 0.75), config.qsim().getStorageCapFactor(), 1e-12);
	}
}

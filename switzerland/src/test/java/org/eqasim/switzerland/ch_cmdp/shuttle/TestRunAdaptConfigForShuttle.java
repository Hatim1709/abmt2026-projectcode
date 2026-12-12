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
import java.util.Map;

import org.eqasim.core.components.network_calibration.NetworkCalibrationConfigGroup;
import org.eqasim.core.simulation.mode_choice.constraints.leg_time.LegTimeConstraintConfigGroup;
import org.eqasim.core.simulation.mode_choice.constraints.leg_time.LegTimeConstraintSingleLegConfigGroup;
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

	private static RunAdaptConfigForShuttle.ServiceOptions service() {
		RunAdaptConfigForShuttle.ServiceOptions service = new RunAdaptConfigForShuttle.ServiceOptions();
		service.fleetPath = "fleet.xml";
		service.stopsPath = "stops.xml";
		service.feederStationIds = List.of("8504225:0:1.link:pt_8504225:0:1", "8504223:0:1.link:pt_8504223:0:1");
		return service;
	}

	private static RunAdaptConfigForShuttle.Options shuttleOptions() {
		RunAdaptConfigForShuttle.Options options = new RunAdaptConfigForShuttle.Options();
		options.services.add(service());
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

		assertNotNull(ShuttleConfigGroup.get(config));
		ShuttleServiceConfigGroup shuttle = ShuttleConfigGroup.get(config).getServiceByMode("shuttle");
		assertEquals("shuttle_feeder", shuttle.feederMode);
		assertTrue(shuttle.useHubRule);
		assertTrue(shuttle.zoneFares);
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
		options.services.get(0).alpha_u = -1.5;
		options.services.get(0).valueStationWait = false;
		options.services.get(0).valueTransfer = false;
		RunAdaptConfigForShuttle.adapt(config, options);

		ShuttleServiceConfigGroup shuttle = ShuttleConfigGroup.get(config).getServiceByMode("shuttle");
		assertEquals(-1.5, shuttle.alpha_u, 0.0);
		assertFalse(shuttle.valueStationWait);
		assertFalse(shuttle.valueTransfer);

		// the values survive writing and reading the config, as on Piora
		File file = new File(folder.getRoot(), "written.xml");
		ConfigUtils.writeConfig(config, file.toString());
		Config read = ConfigUtils.loadConfig(file.toString(), new ShuttleConfigGroup());
		ShuttleServiceConfigGroup readService = ShuttleConfigGroup.get(read).getServiceByMode("shuttle");
		assertEquals(-1.5, readService.alpha_u, 0.0);
		assertFalse(readService.valueStationWait);
		assertFalse(readService.valueTransfer);
	}

	@Test
	public void testWithoutFeeder() throws Exception {
		Config config = createConfig();
		RunAdaptConfigForShuttle.Options options = shuttleOptions();
		options.services.get(0).feederStationIds = List.of();
		RunAdaptConfigForShuttle.adapt(config, options);

		assertFalse(config.getModules().containsKey(MultiModeFeederDrtConfigGroup.GROUP_NAME));
		assertEquals("", ShuttleConfigGroup.get(config).getServiceByMode("shuttle").feederMode);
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
		assertNull(WaitRuleConfigGroup.get(config));
		assertEquals(0.1, config.qsim().getFlowCapFactor(), 0.0);
		assertEquals(Math.pow(0.1, 0.75), config.qsim().getStorageCapFactor(), 1e-12);
	}

	/** The waiting rule: also in the reference run, and the values survive writing and reading. */
	@Test
	public void testWaitRuleInReference() throws Exception {
		Config config = createConfig();
		RunAdaptConfigForShuttle.Options options = new RunAdaptConfigForShuttle.Options();
		options.shuttle = false;
		options.waitRuleFirst_min = 60.0;
		RunAdaptConfigForShuttle.adapt(config, options);

		assertEquals(60.0, WaitRuleConfigGroup.get(config).maxFirstWait_min, 0.0);
		assertEquals(60.0, WaitRuleConfigGroup.get(config).maxTransferWait_min, 0.0);
		assertTrue(DiscreteModeChoiceConfigGroup.getOrCreate(config).getTripConstraints()
				.contains(WaitRuleConstraint.NAME));

		File file = new File(folder.getRoot(), "written.xml");
		ConfigUtils.writeConfig(config, file.toString());
		Config read = ConfigUtils.loadConfig(file.toString(), new WaitRuleConfigGroup());
		assertEquals(60.0, WaitRuleConfigGroup.get(read).maxTransferWait_min, 0.0);
	}

	/** Two services in one run (decision 1): own modes, stops, fleets, promise and constant each. */
	@Test
	public void testTwoServices() throws Exception {
		Config config = createConfig();
		RunAdaptConfigForShuttle.Options options = shuttleOptions();
		RunAdaptConfigForShuttle.ServiceOptions edl = options.services.get(0);
		edl.name = "edl";
		edl.mode = "shuttle_edl";
		edl.feederMode = "shuttle_edl_feeder";
		edl.alpha_u = -2.4;

		RunAdaptConfigForShuttle.ServiceOptions lelocle = service();
		lelocle.name = "lelocle";
		lelocle.mode = "shuttle_lelocle";
		lelocle.feederMode = "shuttle_lelocle_feeder";
		lelocle.fleetPath = "fleet_ll.xml";
		lelocle.stopsPath = "stops_ll.xml";
		lelocle.feederStationIds = List.of("8504389:0:1");
		lelocle.useHubRule = false;
		lelocle.maxWait_min = 10.0;
		lelocle.maxWalk_m = 500.0;
		lelocle.alpha_u = -2.4;
		options.services.add(lelocle);
		options.waitRuleFirst_min = 60.0;

		Files.writeString(new File(folder.getRoot(), "fleet_ll.xml").toPath(), String.join("\n",
				"<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
				"<!DOCTYPE vehicles SYSTEM \"http://matsim.org/files/dtd/dvrp_vehicles_v1.dtd\">", "<vehicles>",
				"<vehicle id=\"ll_1\" start_link=\"2\" t_0=\"32400.0\" t_1=\"54900.0\" capacity=\"8\"/>",
				"</vehicles>"));

		RunAdaptConfigForShuttle.adapt(config, options);

		assertEquals(2, MultiModeDrtConfigGroup.get(config).getModalElements().size());
		DrtConfigGroup ll = MultiModeDrtConfigGroup.get(config).getModalElements().stream()
				.filter(c -> c.getMode().equals("shuttle_lelocle")).findFirst().orElseThrow();
		assertEquals("stops_ll.xml", ll.getTransitStopFile());
		assertEquals("fleet_ll.xml", ll.getVehiclesFile());
		DrtOptimizationConstraintsSetImpl constraints = (DrtOptimizationConstraintsSetImpl) ll
				.addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet();
		assertEquals(600.0, constraints.getMaxWaitTime(), 0.0);
		assertEquals(500.0, constraints.getMaxWalkDistance(), 0.0);

		MultiModeFeederDrtConfigGroup feederGroup = (MultiModeFeederDrtConfigGroup) config.getModules()
				.get(MultiModeFeederDrtConfigGroup.GROUP_NAME);
		assertEquals(2, feederGroup.getModalElements().size());
		FeederDrtConfigGroup llFeeder = feederGroup.getModalElements().stream()
				.filter(f -> f.mode.equals("shuttle_lelocle_feeder")).findFirst().orElseThrow();
		assertEquals("shuttle_lelocle", llFeeder.accessEgressModeName);

		// service hours of each fleet, also for its feeder mode
		Map<String, Map<String, LegTimeConstraintSingleLegConfigGroup>> slots = LegTimeConstraintConfigGroup
				.getOrCreate(config).getSingleLegParameterSetByMainModeByLegMode();
		LegTimeConstraintSingleLegConfigGroup llSlot = slots.get("shuttle_lelocle").get("shuttle_lelocle");
		assertEquals(32400.0, llSlot.getTimeSlotsParameterSets().iterator().next().beginTime, 0.0);
		assertEquals(54900.0, llSlot.getTimeSlotsParameterSets().iterator().next().endTime, 0.0);
		assertEquals(18000.0, slots.get("shuttle_edl").get("shuttle_edl").getTimeSlotsParameterSets().iterator()
				.next().beginTime, 0.0);
		assertNotNull(slots.get("shuttle_lelocle_feeder").get("shuttle_lelocle"));
		assertNotNull(slots.get("shuttle_edl_feeder").get("shuttle_edl"));

		ShuttleConfigGroup shuttle = ShuttleConfigGroup.get(config);
		assertEquals(2, shuttle.getServices().size());
		assertFalse(shuttle.getServiceByMode("shuttle_lelocle").useHubRule);
		assertTrue(shuttle.getServiceByMode("shuttle_edl").useHubRule);
		assertEquals(-2.4, shuttle.getServiceByMode("shuttle_lelocle").alpha_u, 0.0);

		File file = new File(folder.getRoot(), "written.xml");
		ConfigUtils.writeConfig(config, file.toString());
		Config read = ConfigUtils.loadConfig(file.toString(), new ShuttleConfigGroup());
		assertEquals(2, ShuttleConfigGroup.get(read).getServices().size());
		assertEquals("shuttle_lelocle_feeder",
				ShuttleConfigGroup.get(read).getServiceByMode("shuttle_lelocle").feederMode);
	}

	/** Command line: --services with one value for all or one per service. */
	@Test
	public void testParseServices() throws Exception {
		Files.writeString(new File(folder.getRoot(), "ids.txt").toPath(), "# comment\n8504223:0:1\n8504224:0:1\n");
		Files.writeString(new File(folder.getRoot(), "ids_ll.txt").toPath(), "8504389:0:1,8504390:0:2\n");
		String ids = new File(folder.getRoot(), "ids.txt").toString() + ","
				+ new File(folder.getRoot(), "ids_ll.txt").toString();
		String root = folder.getRoot().toString();

		CommandLine cmd = new CommandLine.Builder(new String[] { "--services", "edl,lelocle", //
				"--fleet-path", root + "/fleet.xml," + root + "/fleet_ll.xml", //
				"--stops-path", root + "/stops.xml," + root + "/stops_ll.xml", //
				"--feeder-station-ids-path", ids, //
				"--max-wait-min", "15,10", "--use-hub-rule", "true,false", "--shuttle-constant", "-2.4", //
				"--wait-rule-min", "60" }) //
				.allowOptions("services", "fleet-path", "stops-path", "feeder-station-ids-path", "max-wait-min",
						"use-hub-rule", "shuttle-constant", "wait-rule-min")
				.build();

		RunAdaptConfigForShuttle.Options options = RunAdaptConfigForShuttle.parseOptions(cmd, folder.getRoot().toPath());
		assertEquals(2, options.services.size());
		RunAdaptConfigForShuttle.ServiceOptions edl = options.services.get(0);
		RunAdaptConfigForShuttle.ServiceOptions ll = options.services.get(1);
		assertEquals("shuttle_edl", edl.mode);
		assertEquals("shuttle_lelocle_feeder", ll.feederMode);
		assertEquals("fleet_ll.xml", ll.fleetPath);
		assertEquals(15.0, edl.maxWait_min, 0.0);
		assertEquals(10.0, ll.maxWait_min, 0.0);
		assertTrue(edl.useHubRule);
		assertFalse(ll.useHubRule);
		assertEquals(-2.4, edl.alpha_u, 0.0);
		assertEquals(-2.4, ll.alpha_u, 0.0);
		assertEquals(List.of("8504223:0:1", "8504224:0:1"), edl.feederStationIds);
		assertEquals(List.of("8504389:0:1", "8504390:0:2"), ll.feederStationIds);
		assertEquals(60.0, options.waitRuleFirst_min, 0.0);
		assertEquals(60.0, options.waitRuleTransfer_min, 0.0);
	}
}

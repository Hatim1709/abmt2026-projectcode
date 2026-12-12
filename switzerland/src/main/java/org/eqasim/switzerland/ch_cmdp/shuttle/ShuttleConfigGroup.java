package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigGroup;
import org.matsim.core.config.ReflectiveConfigGroup;

/**
 * The shuttle services of a run: one parameter set {@link ShuttleServiceConfigGroup} ("service") per service.
 *
 * <p>Each service is a MATSim DRT mode (config group "multiModeDrt": stops, service promise and fleet) and,
 * optionally, an eqasim feeder mode (config group "multiModeFeederDrt"). {@link RunAdaptConfigForShuttle} writes all
 * groups into a config; the presence of this group switches the {@link ShuttleModule} on.
 */
public class ShuttleConfigGroup extends ReflectiveConfigGroup {
	public static final String GROUP_NAME = "shuttle";

	public ShuttleConfigGroup() {
		super(GROUP_NAME);
	}

	@Override
	public ConfigGroup createParameterSet(String type) {
		if (ShuttleServiceConfigGroup.SET_NAME.equals(type)) {
			return new ShuttleServiceConfigGroup();
		}

		throw new IllegalArgumentException("Unknown parameter set in the shuttle config group: " + type);
	}

	@Override
	public void addParameterSet(ConfigGroup set) {
		if (!(set instanceof ShuttleServiceConfigGroup service)) {
			throw new IllegalArgumentException("The shuttle config group only takes 'service' parameter sets");
		}

		Set<String> modes = new HashSet<>();
		for (ShuttleServiceConfigGroup existing : getServices()) {
			modes.add(existing.mode);
			if (existing.hasFeeder()) {
				modes.add(existing.feederMode);
			}
		}

		if (modes.contains(service.mode) || (service.hasFeeder() && modes.contains(service.feederMode))
				|| service.mode.equals(service.feederMode)) {
			throw new IllegalArgumentException("Shuttle services must have distinct modes: " + service.mode + ", "
					+ service.feederMode);
		}

		super.addParameterSet(set);
	}

	public void addService(ShuttleServiceConfigGroup service) {
		addParameterSet(service);
	}

	public List<ShuttleServiceConfigGroup> getServices() {
		List<ShuttleServiceConfigGroup> services = new ArrayList<>();
		for (ConfigGroup set : getParameterSets(ShuttleServiceConfigGroup.SET_NAME)) {
			services.add((ShuttleServiceConfigGroup) set);
		}
		return services;
	}

	/** The service whose DRT mode or feeder mode this is, or null. */
	public ShuttleServiceConfigGroup getServiceByMode(String mode) {
		for (ShuttleServiceConfigGroup service : getServices()) {
			if (service.mode.equals(mode) || (service.hasFeeder() && service.feederMode.equals(mode))) {
				return service;
			}
		}
		return null;
	}

	public static ShuttleConfigGroup get(Config config) {
		return (ShuttleConfigGroup) config.getModules().get(GROUP_NAME);
	}
}

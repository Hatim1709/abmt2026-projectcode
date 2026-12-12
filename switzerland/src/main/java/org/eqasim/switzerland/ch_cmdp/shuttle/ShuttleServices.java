package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigGroup;
import org.matsim.core.router.TripStructureUtils;

/**
 * The shuttle services of a run with their stops, looked up by mode. One instance per simulation (provided by
 * {@link ShuttleModule}); every mode choice component finds the service of a trip here.
 */
public class ShuttleServices {
	/** One service: its settings and its stops. */
	public record Service(ShuttleServiceConfigGroup config, ShuttleStops stops) {
	}

	private final List<Service> services;
	private final Map<String, Service> byDrtMode = new HashMap<>();
	private final Map<String, Service> byFeederMode = new HashMap<>();

	public ShuttleServices(List<Service> services) {
		this.services = List.copyOf(services);

		for (Service service : services) {
			byDrtMode.put(service.config().mode, service);
			if (service.config().hasFeeder()) {
				byFeederMode.put(service.config().feederMode, service);
			}
		}
	}

	/** Reads every service's stops file and walking distance from its DRT config group. */
	public static ShuttleServices fromConfig(Config config) {
		ShuttleConfigGroup shuttleConfig = ShuttleConfigGroup.get(config);
		if (shuttleConfig == null || shuttleConfig.getServices().isEmpty()) {
			throw new IllegalStateException("The shuttle config group has no service");
		}

		List<Service> services = new ArrayList<>();
		for (ShuttleServiceConfigGroup serviceConfig : shuttleConfig.getServices()) {
			DrtConfigGroup drtConfig = MultiModeDrtConfigGroup.get(config).getModalElements().stream()
					.filter(c -> c.getMode().equals(serviceConfig.mode)).findFirst()
					.orElseThrow(() -> new IllegalStateException("No DRT config for mode " + serviceConfig.mode));
			URL stopsFile = ConfigGroup.getInputFileURL(config.getContext(), drtConfig.getTransitStopFile());
			double walkingDistance_m = drtConfig.addOrGetDrtOptimizationConstraintsParams()
					.addOrGetDefaultDrtOptimizationConstraintsSet().getMaxWalkDistance();
			services.add(new Service(serviceConfig, ShuttleStops.read(stopsFile, walkingDistance_m)));
		}

		return new ShuttleServices(services);
	}

	public List<Service> all() {
		return Collections.unmodifiableList(services);
	}

	/** Service of a DRT mode, or null. */
	public Service byDrtMode(String mode) {
		return byDrtMode.get(mode);
	}

	/** Service of a feeder mode, or null. */
	public Service byFeederMode(String mode) {
		return byFeederMode.get(mode);
	}

	/** Service of a DRT or feeder mode, or null. */
	public Service byAnyMode(String mode) {
		Service service = byDrtMode.get(mode);
		return service != null ? service : byFeederMode.get(mode);
	}

	public boolean isDrtMode(String mode) {
		return byDrtMode.containsKey(mode);
	}

	public boolean isFeederMode(String mode) {
		return byFeederMode.containsKey(mode);
	}

	/** All DRT and feeder modes of all services. */
	public Set<String> allModes() {
		Set<String> modes = new LinkedHashSet<>(byDrtMode.keySet());
		modes.addAll(byFeederMode.keySet());
		return modes;
	}

	public Collection<String> drtModes() {
		return byDrtMode.keySet();
	}

	/**
	 * The service of a shuttle trip or trip part: the service of the first leg whose mode is a DRT mode, else of the
	 * first leg whose routing mode is a shuttle mode. Throws if there is none.
	 */
	public Service ofElements(List<? extends PlanElement> elements) {
		for (Leg leg : TripStructureUtils.getLegs(elements)) {
			Service service = byDrtMode.get(leg.getMode());
			if (service != null) {
				return service;
			}
		}

		for (Leg leg : TripStructureUtils.getLegs(elements)) {
			String routingMode = leg.getRoutingMode();
			if (routingMode != null && byAnyMode(routingMode) != null) {
				return byAnyMode(routingMode);
			}
		}

		throw new IllegalStateException("Not a shuttle trip: no leg of a shuttle mode");
	}
}

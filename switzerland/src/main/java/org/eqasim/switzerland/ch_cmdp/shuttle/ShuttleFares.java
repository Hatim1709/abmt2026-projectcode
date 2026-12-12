package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eqasim.switzerland.ch_cmdp.mode_choice.costs.SwissPtCostModel;
import org.eqasim.switzerland.ch_cmdp.mode_choice.costs.pt.SwissPtStageCostCalculator;
import org.eqasim.switzerland.ch_cmdp.mode_choice.parameters.SwissCostParameters;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.predictors.SwissPersonPredictor;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.predictors.SwissPtRoutePredictor;
import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.variables.SwissPtVariables;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.NetworkOfDistances;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.ZonalRegistry;
import org.eqasim.switzerland.ch_cmdp.utils.pricing.inputs.Zone;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.algorithms.TransportModeNetworkFilter;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.router.costcalculators.OnlyTimeDependentTravelDisutility;
import org.matsim.core.router.speedy.SpeedyALTFactory;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.LeastCostPathCalculator.Path;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.trafficmonitoring.FreeSpeedTravelTime;
import org.matsim.core.utils.collections.QuadTree;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.pt.routes.DefaultTransitPassengerRoute;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitRoute;
import org.matsim.pt.transitSchedule.api.TransitRouteStop;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

/**
 * Zone-exact fares for the shuttles (decision 6 of the consolidation, 11 December 2026): the Swiss public
 * transport fare calculator ({@link SwissPtCostModel}) prices a shuttle ride as a public transport ride between its
 * stops, so passes, half-fare cards, fare authorities and zones work exactly as for a bus.
 *
 * <p>How: the calculator reads the zones of every stop a public transport route visits between boarding and
 * alighting. For each pair of shuttle stop links of a service, a private "pricing" transit route is built once at
 * the start, in a private copy of the schedule that is never simulated:
 * <ul>
 * <li>its first and last stop are the public stops of the two shuttle stops (same ID, or the nearest public stop
 * with fare zones if the shuttle stop is new);</li>
 * <li>in between, it visits the public stops that bring in the zones the shuttle's road path passes through: the
 * fastest road path between the two stop links (free speed) is followed node by node, and at each node the
 * nearest public stop with fare zones (within {@link #MAX_ZONE_STOP_DISTANCE_M}, sharing the fare authorities of
 * both end stops) is taken; it is added if it brings a zone not seen yet. This extends Nelli's Le Locle method,
 * which used the end stops only.</li>
 * </ul>
 * A shuttle leg is then replaced by a public transport leg on that route for pricing only; the plan is not changed.
 *
 * <p>The object is built once per simulation and only read afterwards. Cost models that use it are made per thread
 * ({@link #createCostModel}), because eqasim's predictors cache their last result.
 */
public class ShuttleFares {
	private static final Logger logger = LogManager.getLogger(ShuttleFares.class);

	/** Public stops further than this from a node of the road path do not count for the zones passed through. */
	static final double MAX_ZONE_STOP_DISTANCE_M = 1000.0;

	/** Public stops further than this from a new shuttle stop cannot stand in for it. */
	static final double MAX_TWIN_DISTANCE_M = 3000.0;

	private final TransitSchedule pricingSchedule;
	private final TransitLine pricingLine;
	private final ZonalRegistry zones;
	private final NetworkOfDistances distances;
	private final ShuttleServices services;

	/** Key: DRT mode, start link, end link. */
	private final Map<String, Proxy> proxies = new HashMap<>();

	/** A pricing route between the public stand-ins of two shuttle stop links. */
	record Proxy(TransitStopFacility access, TransitStopFacility egress, TransitRoute route) {
	}

	public ShuttleFares(ShuttleServices services, Network network, TransitSchedule schedule, ZonalRegistry zones,
			NetworkOfDistances distances) {
		this.services = services;
		this.zones = zones;
		this.distances = distances;

		pricingSchedule = ScenarioUtils.createScenario(ConfigUtils.createConfig()).getTransitSchedule();
		schedule.getFacilities().values().forEach(pricingSchedule::addStopFacility);
		schedule.getTransitLines().values().forEach(pricingSchedule::addTransitLine);

		TransitScheduleFactory factory = pricingSchedule.getFactory();
		pricingLine = factory.createTransitLine(Id.create("__shuttle_pricing_only__", TransitLine.class));
		if (schedule.getTransitLines().containsKey(pricingLine.getId())) {
			throw new IllegalStateException("Pricing line ID collision");
		}
		pricingSchedule.addTransitLine(pricingLine);

		boolean anyZoneFares = services.all().stream().anyMatch(s -> s.config().zoneFares);
		if (!anyZoneFares) {
			return;
		}

		// public stops with fare zones, for stand-ins and zones passed through
		QuadTree<TransitStopFacility> zonedStops = zonedStopTree(schedule);

		Network carNetwork = NetworkUtils.createNetwork();
		new TransportModeNetworkFilter(network).filter(carNetwork, Set.of(TransportMode.car));
		FreeSpeedTravelTime travelTime = new FreeSpeedTravelTime();
		LeastCostPathCalculator router = new SpeedyALTFactory().createPathCalculator(carNetwork,
				new OnlyTimeDependentTravelDisutility(travelTime), travelTime);

		int routeIndex = 0;
		for (ShuttleServices.Service service : services.all()) {
			if (!service.config().zoneFares) {
				continue;
			}

			Map<Id<Link>, TransitStopFacility> twinByLink = twinsByLink(service, schedule, zonedStops);
			int extraZones = 0;

			for (Map.Entry<Id<Link>, TransitStopFacility> from : twinByLink.entrySet()) {
				for (Map.Entry<Id<Link>, TransitStopFacility> to : twinByLink.entrySet()) {
					List<TransitStopFacility> stops = new ArrayList<>();
					stops.add(from.getValue());

					if (!from.getKey().equals(to.getKey())) {
						List<TransitStopFacility> passed = stopsForZonesPassed(carNetwork, router, from.getKey(),
								to.getKey(), from.getValue(), to.getValue(), zonedStops);
						extraZones += passed.size();
						for (TransitStopFacility stop : passed) {
							if (!stops.contains(stop)) {
								stops.add(stop);
							}
						}
					}

					if (!stops.contains(to.getValue())) {
						stops.add(to.getValue());
					}

					List<TransitRouteStop> routeStops = new ArrayList<>();
					for (int i = 0; i < stops.size(); i++) {
						routeStops.add(factory.createTransitRouteStop(stops.get(i), i, i));
					}

					TransitRoute route = factory.createTransitRoute(
							Id.create("fare_" + (routeIndex++), TransitRoute.class),
							RouteUtils.createLinkNetworkRouteImpl(stops.get(0).getLinkId(),
									stops.get(stops.size() - 1).getLinkId()),
							routeStops, "bus");
					pricingLine.addRoute(route);
					proxies.put(key(service.config().mode, from.getKey(), to.getKey()),
							new Proxy(from.getValue(), to.getValue(), route));
				}
			}

			logger.info(String.format("Shuttle fares for %s: %d stop links, %d pricing routes, %d stops added for zones "
					+ "passed through", service.config().name, twinByLink.size(), twinByLink.size() * twinByLink.size(),
					extraZones));
		}
	}

	private static String key(String mode, Id<Link> from, Id<Link> to) {
		return mode + "\n" + from + "\n" + to;
	}

	/** The fare zones of a public stop, matched as SwissPtRoutePredictor matches them. */
	Set<Zone> zonesOf(TransitStopFacility stop) {
		String id = stop.getId().toString().replaceAll("\\.link.*$", "");
		String simplified = id.contains(":") ? id.split("[:\\.]")[0] : id;
		Set<Zone> result = new HashSet<>(zones.getZones(id));
		result.addAll(zones.getZones(simplified));
		return result;
	}

	private Set<String> authoritiesOf(TransitStopFacility stop) {
		Set<String> result = new HashSet<>();
		for (Zone zone : zonesOf(stop)) {
			result.add(zone.getAuthority().getId());
		}
		return result;
	}

	/**
	 * The fare authorities that price a ride between two stops, as SwissPtRoutePredictor chooses them: of the
	 * authorities both stops belong to, those with the highest priority (fare networks 1-2 before SBB's distance
	 * tariff, 0). Empty if the stops share none.
	 */
	Set<String> pricingAuthorities(TransitStopFacility from, TransitStopFacility to) {
		Map<String, Integer> fromPriorities = new HashMap<>();
		for (Zone zone : zonesOf(from)) {
			fromPriorities.put(zone.getAuthority().getId(), zone.getAuthority().getPriority());
		}

		Map<String, Integer> common = new HashMap<>();
		for (Zone zone : zonesOf(to)) {
			if (fromPriorities.containsKey(zone.getAuthority().getId())) {
				common.put(zone.getAuthority().getId(), zone.getAuthority().getPriority());
			}
		}

		int highest = common.values().stream().mapToInt(Integer::intValue).max().orElse(Integer.MIN_VALUE);
		Set<String> result = new HashSet<>();
		common.forEach((id, priority) -> {
			if (priority == highest) {
				result.add(id);
			}
		});
		return result;
	}

	private QuadTree<TransitStopFacility> zonedStopTree(TransitSchedule schedule) {
		double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
		double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
		List<TransitStopFacility> zoned = new ArrayList<>();

		for (TransitStopFacility stop : schedule.getFacilities().values()) {
			if (!zonesOf(stop).isEmpty()) {
				zoned.add(stop);
				Coord c = stop.getCoord();
				minX = Math.min(minX, c.getX());
				minY = Math.min(minY, c.getY());
				maxX = Math.max(maxX, c.getX());
				maxY = Math.max(maxY, c.getY());
			}
		}

		if (zoned.isEmpty()) {
			throw new IllegalStateException("No public transport stop has fare zones");
		}

		QuadTree<TransitStopFacility> tree = new QuadTree<>(minX, minY, maxX + 1, maxY + 1);
		for (TransitStopFacility stop : zoned) {
			tree.put(stop.getCoord().getX(), stop.getCoord().getY(), stop);
		}
		return tree;
	}

	/**
	 * For each link that carries a shuttle stop of the service: the public stop that stands in for it in pricing.
	 * The stop with the same ID if it has fare zones, otherwise the nearest public stop with fare zones. If several
	 * shuttle stops share a link, the one with the smallest ID is used.
	 */
	private Map<Id<Link>, TransitStopFacility> twinsByLink(ShuttleServices.Service service, TransitSchedule schedule,
			QuadTree<TransitStopFacility> zonedStops) {
		Map<Id<Link>, TransitStopFacility> shuttleStopByLink = new TreeMap<>();
		for (TransitStopFacility stop : service.stops().facilities()) {
			TransitStopFacility existing = shuttleStopByLink.get(stop.getLinkId());
			if (existing == null || stop.getId().toString().compareTo(existing.getId().toString()) < 0) {
				shuttleStopByLink.put(stop.getLinkId(), stop);
			}
		}

		Map<Id<Link>, TransitStopFacility> twins = new TreeMap<>();
		int standIns = 0;
		for (Map.Entry<Id<Link>, TransitStopFacility> entry : shuttleStopByLink.entrySet()) {
			TransitStopFacility shuttleStop = entry.getValue();
			TransitStopFacility same = schedule.getFacilities().get(shuttleStop.getId());
			TransitStopFacility twin;

			if (same != null && !zonesOf(same).isEmpty()) {
				twin = same;
			} else {
				twin = zonedStops.getClosest(shuttleStop.getCoord().getX(), shuttleStop.getCoord().getY());
				if (CoordUtils.calcEuclideanDistance(twin.getCoord(), shuttleStop.getCoord()) > MAX_TWIN_DISTANCE_M) {
					throw new IllegalStateException("No public stop with fare zones near shuttle stop "
							+ shuttleStop.getId() + " of " + service.config().name);
				}
				standIns++;
			}

			twins.put(entry.getKey(), twin);
		}

		Set<String> zoneNames = new java.util.TreeSet<>();
		for (TransitStopFacility twin : twins.values()) {
			for (Zone zone : zonesOf(twin)) {
				zoneNames.add(zone.getAuthority().getId() + ":" + zone.getZoneId());
			}
		}
		logger.info(String.format("Shuttle fares for %s: %d shuttle stop links, %d priced like the nearest public stop; "
				+ "zones of the stops: %s", service.config().name, twins.size(), standIns, zoneNames));
		return twins;
	}

	/**
	 * Public stops along the fastest road path from one stop link to another that bring zones not yet seen, in path
	 * order. Only the authorities that price the ride count ({@link #pricingAuthorities}): a stop qualifies if it
	 * belongs to all of them, and it is added if it brings a zone of one of them not seen yet. A stop may lack a
	 * lower-priority authority of the end stops (typically SBB's distance tariff): the calculator then drops that
	 * authority from the common set, which does not change the authority that prices the ride.
	 */
	List<TransitStopFacility> stopsForZonesPassed(Network carNetwork, LeastCostPathCalculator router,
			Id<Link> fromLinkId, Id<Link> toLinkId, TransitStopFacility fromStop, TransitStopFacility toStop,
			QuadTree<TransitStopFacility> zonedStops) {
		Link fromLink = carNetwork.getLinks().get(fromLinkId);
		Link toLink = carNetwork.getLinks().get(toLinkId);
		if (fromLink == null || toLink == null) {
			throw new IllegalStateException("Shuttle stop link not in the car network: " + fromLinkId + " or " + toLinkId);
		}

		Set<String> commonAuthorities = pricingAuthorities(fromStop, toStop);
		if (commonAuthorities.isEmpty()) {
			return List.of();
		}

		Set<String> seenZones = new HashSet<>();
		for (TransitStopFacility end : List.of(fromStop, toStop)) {
			for (Zone zone : zonesOf(end)) {
				if (commonAuthorities.contains(zone.getAuthority().getId())) {
					seenZones.add(zone.getAuthority().getId() + ":" + zone.getZoneId());
				}
			}
		}

		Path path = router.calcLeastCostPath(fromLink.getToNode(), toLink.getFromNode(), 0.0, null, null);
		if (path == null) {
			throw new IllegalStateException("No road path between shuttle stop links " + fromLinkId + " and " + toLinkId);
		}

		LinkedHashSet<TransitStopFacility> result = new LinkedHashSet<>();
		for (Node node : path.nodes) {
			TransitStopFacility nearest = null;
			double nearestDistance = Double.POSITIVE_INFINITY;

			Collection<TransitStopFacility> candidates = zonedStops.getDisk(node.getCoord().getX(),
					node.getCoord().getY(), MAX_ZONE_STOP_DISTANCE_M);
			for (TransitStopFacility candidate : candidates) {
				if (!authoritiesOf(candidate).containsAll(commonAuthorities)) {
					continue;
				}
				double distance = CoordUtils.calcEuclideanDistance(candidate.getCoord(), node.getCoord());
				if (distance < nearestDistance) {
					nearest = candidate;
					nearestDistance = distance;
				}
			}

			if (nearest == null) {
				continue;
			}

			boolean newZone = false;
			for (Zone zone : zonesOf(nearest)) {
				if (commonAuthorities.contains(zone.getAuthority().getId())
						&& seenZones.add(zone.getAuthority().getId() + ":" + zone.getZoneId())) {
					newZone = true;
				}
			}

			if (newZone) {
				result.add(nearest);
			}
		}

		return new ArrayList<>(result);
	}

	/** Whether shuttle legs of this DRT mode are priced zone-exact. */
	public boolean isZoneExact(String drtMode) {
		ShuttleServices.Service service = services.byDrtMode(drtMode);
		return service != null && service.config().zoneFares;
	}

	/**
	 * The plan elements for pricing: every shuttle leg of a zone-exact service replaced by a public transport leg on
	 * its pricing route; all other elements unchanged.
	 */
	public List<PlanElement> forPricing(List<? extends PlanElement> elements) {
		List<PlanElement> result = new ArrayList<>(elements.size());

		for (PlanElement element : elements) {
			if (element instanceof Leg leg && isZoneExact(leg.getMode())) {
				Id<Link> from = leg.getRoute().getStartLinkId();
				Id<Link> to = leg.getRoute().getEndLinkId();
				Proxy proxy = proxies.get(key(leg.getMode(), from, to));
				if (proxy == null) {
					throw new IllegalStateException("No pricing route for a shuttle ride from link " + from + " to " + to);
				}

				DefaultTransitPassengerRoute route = new DefaultTransitPassengerRoute(proxy.access().getLinkId(),
						proxy.egress().getLinkId(), proxy.access().getId(), proxy.egress().getId(), pricingLine.getId(),
						proxy.route().getId());
				route.setDistance(leg.getRoute().getDistance());
				double travelTime_s = leg.getTravelTime().isDefined() ? leg.getTravelTime().seconds()
						: ((DrtRoute) leg.getRoute()).getMaxTravelTime();
				double departureTime_s = leg.getDepartureTime().isDefined() ? leg.getDepartureTime().seconds() : 0.0;
				route.setTravelTime(travelTime_s);
				route.setBoardingTime(departureTime_s);

				Leg pt = PopulationUtils.createLeg(TransportMode.pt);
				pt.setDepartureTime(departureTime_s);
				pt.setTravelTime(travelTime_s);
				pt.setRoute(route);
				result.add(pt);
			} else {
				result.add(element);
			}
		}

		return result;
	}

	/** The private schedule with the pricing routes (for tests). */
	TransitSchedule pricingSchedule() {
		return pricingSchedule;
	}

	/** The pricing route of a ride (for tests and logs), or null. */
	TransitRoute pricingRoute(String drtMode, Id<Link> from, Id<Link> to) {
		Proxy proxy = proxies.get(key(drtMode, from, to));
		return proxy == null ? null : proxy.route();
	}

	/**
	 * A Swiss public transport cost model that prices on the private schedule with the pricing routes. Make one per
	 * user: eqasim's predictors cache their last result and are not shared between threads.
	 */
	public SwissPtCostModel createCostModel(SwissCostParameters costParameters, SwissPersonPredictor personPredictor,
			SwissPtStageCostCalculator calculator) {
		SwissPtRoutePredictor predictor = new SwissPtRoutePredictor(pricingSchedule, zones, distances) {
			@Override
			public SwissPtVariables predictVariables(Person person, DiscreteModeChoiceTrip trip,
					List<? extends PlanElement> elements) {
				return predictPtVariables(elements); // no cache: whole trips and parts of trips are priced
			}
		};
		return new SwissPtCostModel(costParameters, personPredictor, predictor, calculator);
	}
}

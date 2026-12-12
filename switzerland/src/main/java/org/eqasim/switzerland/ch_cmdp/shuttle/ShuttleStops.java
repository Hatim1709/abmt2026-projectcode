package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Link;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.pt.transitSchedule.api.TransitScheduleReader;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

/**
 * The shuttle's stops, read from the DRT stops file that shuttle_inputs.py writes (MATSim transit schedule
 * format, stops only). A stop is a hub if its attribute "hub" is true.
 *
 * <p>Used for two checks: whether a place lies within walking distance of any stop (the DRT setting
 * maxWalkDistance, straight line, as the DRT router measures it), and whether a link carries a hub. Hubs are
 * identified by link because a DRT route records links, not stops.
 */
public class ShuttleStops {
	private final List<Coord> coords = new ArrayList<>();
	private final List<TransitStopFacility> facilities = new ArrayList<>();
	private final Set<Id<Link>> hubLinks = new HashSet<>();
	private final double walkingDistance_m;

	public ShuttleStops(Collection<TransitStopFacility> stops, double walkingDistance_m) {
		this.walkingDistance_m = walkingDistance_m;

		for (TransitStopFacility stop : stops) {
			coords.add(stop.getCoord());
			facilities.add(stop);

			if (Boolean.TRUE.equals(stop.getAttributes().getAttribute("hub"))) {
				hubLinks.add(stop.getLinkId());
			}
		}

		if (coords.isEmpty()) {
			throw new IllegalStateException("The shuttle stops file contains no stops");
		}
	}

	public static ShuttleStops read(URL stopsFile, double walkingDistance_m) {
		Config config = ConfigUtils.createConfig();
		config.transit().setUseTransit(true);
		Scenario scenario = ScenarioUtils.createScenario(config);
		new TransitScheduleReader(scenario).readURL(stopsFile);
		return new ShuttleStops(scenario.getTransitSchedule().getFacilities().values(), walkingDistance_m);
	}

	/** True if a stop lies within the shuttle's walking distance of the coordinate (straight line). */
	public boolean isWithinWalkingDistance(Coord coord) {
		if (coord == null) {
			return false;
		}

		for (Coord stop : coords) {
			if (CoordUtils.calcEuclideanDistance(stop, coord) <= walkingDistance_m) {
				return true;
			}
		}

		return false;
	}

	public boolean isHubLink(Id<Link> linkId) {
		return hubLinks.contains(linkId);
	}

	public int numberOfStops() {
		return coords.size();
	}

	/** The stops as read from the stops file (ID, coordinate, link). */
	public List<TransitStopFacility> facilities() {
		return List.copyOf(facilities);
	}

	public double walkingDistance_m() {
		return walkingDistance_m;
	}

	public int numberOfHubLinks() {
		return hubLinks.size();
	}
}

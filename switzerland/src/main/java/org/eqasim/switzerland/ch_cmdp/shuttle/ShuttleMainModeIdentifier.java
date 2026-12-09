package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.List;
import java.util.Set;

import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.core.router.AnalysisMainModeIdentifier;
import org.matsim.core.router.DefaultAnalysisMainModeIdentifier;
import org.matsim.core.router.TripStructureUtils;

/**
 * Main mode of a trip in MATSim's outputs (main_mode in output_trips.csv, modestats.csv).
 *
 * <p>MATSim's default identifier ranks the legs' modes by a fixed list and fails on a feeder trip (walk,
 * shuttle, train), whose shuttle mode it does not know. This identifier returns the routing mode for shuttle and
 * feeder trips and leaves every other trip to MATSim's default, so the reference run (which uses the default)
 * and the shuttle runs label all other trips the same way. Routing mode alone would differ for some of them:
 * a "pt" trip with only walking legs, for example, is "walk" for the default identifier.
 */
public class ShuttleMainModeIdentifier implements AnalysisMainModeIdentifier {
	private final AnalysisMainModeIdentifier delegate = new DefaultAnalysisMainModeIdentifier();
	private final Set<String> shuttleModes;

	public ShuttleMainModeIdentifier(Set<String> shuttleModes) {
		this.shuttleModes = shuttleModes;
	}

	@Override
	public String identifyMainMode(List<? extends PlanElement> tripElements) {
		for (PlanElement element : tripElements) {
			if (element instanceof Leg leg) {
				String routingMode = TripStructureUtils.getRoutingMode(leg);
				if (routingMode != null && shuttleModes.contains(routingMode)) {
					return routingMode;
				}
			}
		}
		return delegate.identifyMainMode(tripElements);
	}
}

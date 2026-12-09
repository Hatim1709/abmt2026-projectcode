package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.Collection;
import java.util.List;

import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.mode_availability.SwissDetailedModeAvailability;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.contribs.discrete_mode_choice.model.mode_availability.ModeAvailability;

import com.google.inject.Inject;

/**
 * The Swiss mode availability plus the two shuttle modes, for every person who has at least one trip starting
 * or ending within walking distance of a shuttle stop. Everybody else keeps the Swiss choice set.
 *
 * <p>Why restrict it: the mode choice compares all mode combinations of a tour, so every extra mode makes the
 * choice slower for everybody. Most people in the canton never come near the shuttle. Freight agents keep
 * their single mode.
 *
 * <p>eqasim's own wrappers are not used: the feeder wrapper hides a DRT mode that a feeder mode uses, but we
 * want both shuttle-only trips and feeder trips.
 */
public class ShuttleModeAvailability implements ModeAvailability {
	public static final String NAME = "ShuttleModeAvailability";

	private final ModeAvailability delegate = new SwissDetailedModeAvailability();
	private final ShuttleStops stops;
	private final ShuttleConfigGroup config;

	@Inject
	public ShuttleModeAvailability(ShuttleStops stops, ShuttleConfigGroup config) {
		this.stops = stops;
		this.config = config;
	}

	@Override
	public Collection<String> getAvailableModes(Person person, List<DiscreteModeChoiceTrip> trips) {
		Collection<String> modes = delegate.getAvailableModes(person, trips);

		if (modes.contains("truck")) {
			return modes; // freight
		}

		for (DiscreteModeChoiceTrip trip : trips) {
			if (stops.isWithinWalkingDistance(trip.getOriginActivity().getCoord())
					|| stops.isWithinWalkingDistance(trip.getDestinationActivity().getCoord())) {
				modes.add(config.mode);

				if (!config.feederMode.isEmpty()) {
					modes.add(config.feederMode);
				}

				break;
			}
		}

		return modes;
	}
}

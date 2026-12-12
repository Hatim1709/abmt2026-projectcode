package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.Collection;
import java.util.List;

import org.eqasim.switzerland.ch_cmdp.mode_choice.utilities.mode_availability.SwissDetailedModeAvailability;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceTrip;
import org.matsim.contribs.discrete_mode_choice.model.mode_availability.ModeAvailability;

import com.google.inject.Inject;

/**
 * The Swiss mode availability plus, for each shuttle service, its two modes (shuttle-only and feeder) for every
 * person who has at least one trip starting or ending within walking distance of one of that service's stops.
 * Everybody else keeps the Swiss choice set.
 *
 * <p>Why restrict it: the mode choice compares all mode combinations of a tour, so every extra mode makes the
 * choice slower for everybody. Most people in the canton never come near a shuttle. Freight agents keep their
 * single mode.
 *
 * <p>eqasim's own wrappers are not used: the feeder wrapper hides a DRT mode that a feeder mode uses, but we
 * want both shuttle-only trips and feeder trips.
 */
public class ShuttleModeAvailability implements ModeAvailability {
	public static final String NAME = "ShuttleModeAvailability";

	private final ModeAvailability delegate = new SwissDetailedModeAvailability();
	private final ShuttleServices services;

	@Inject
	public ShuttleModeAvailability(ShuttleServices services) {
		this.services = services;
	}

	@Override
	public Collection<String> getAvailableModes(Person person, List<DiscreteModeChoiceTrip> trips) {
		Collection<String> modes = delegate.getAvailableModes(person, trips);

		if (modes.contains("truck")) {
			return modes; // freight
		}

		for (ShuttleServices.Service service : services.all()) {
			for (DiscreteModeChoiceTrip trip : trips) {
				if (service.stops().isWithinWalkingDistance(trip.getOriginActivity().getCoord())
						|| service.stops().isWithinWalkingDistance(trip.getDestinationActivity().getCoord())) {
					modes.add(service.config().mode);

					if (service.config().hasFeeder()) {
						modes.add(service.config().feederMode);
					}

					break;
				}
			}
		}

		return modes;
	}
}

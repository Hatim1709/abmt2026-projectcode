package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eqasim.core.simulation.mode_choice.utilities.variables.PtVariables;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.core.controler.events.IterationEndsEvent;
import org.matsim.core.controler.listener.IterationEndsListener;
import org.matsim.core.utils.misc.OptionalTime;
import org.matsim.pt.routes.TransitPassengerRoute;

/**
 * Keeps invalid utilities (NaN or infinite) of the shuttle options away from the mode choice, and reports them.
 *
 * <p>Why: the discrete mode choice is meant to skip a candidate with an invalid utility and write a warning. But
 * the code that writes the warning (TourBasedModel.buildIllegalUtilityMessage, discrete mode choice 2025w33, the
 * same in 2026w12) looks up the trip with an index that only fits an agent's first tour. For any later tour it
 * throws, the replanning thread dies and the run stops (shuttle test on Piora, 9 December 2026). So the shuttle
 * estimators hand {@link #INVALID_UTILITY} to the mode choice instead, a valid number far below any real utility,
 * and {@link ShuttleConstraint} removes the candidates that carry it: the option is unavailable for that trip.
 *
 * <p>The log lines give the kind of option, the utility terms, the trip variables and the legs (modes and
 * durations); never person IDs, locations or clock times. The first {@link #DETAILED_LOGS} cases of each kind
 * are logged in full, and every iteration ends with a count per kind.
 */
public class ShuttleDiagnostics implements IterationEndsListener {
	/** Utility given to an option whose utility is not a valid number. */
	public static final double INVALID_UTILITY = -1.0e4;

	public static final String SHUTTLE = "shuttle trip";
	public static final String FEEDER_SEGMENT = "shuttle part of a shuttle + train trip";
	public static final String FEEDER = "shuttle + train trip";

	static final int DETAILED_LOGS = 20;
	static final String PREFIX = "[ShuttleDiagnostics] ";

	private static final Logger logger = LogManager.getLogger(ShuttleDiagnostics.class);

	private final Map<String, AtomicInteger> iterationCounts = new ConcurrentHashMap<>();
	private final Map<String, AtomicInteger> detailedLogs = new ConcurrentHashMap<>();

	/**
	 * @return the utility if it is a valid number; otherwise {@link #INVALID_UTILITY}, and the case is counted and,
	 *         for the first ones of each kind, logged with the details
	 */
	public double check(String kind, double utility, Supplier<String> details) {
		if (Double.isFinite(utility)) {
			return utility;
		}

		iterationCounts.computeIfAbsent(kind, k -> new AtomicInteger()).incrementAndGet();
		int logged = detailedLogs.computeIfAbsent(kind, k -> new AtomicInteger()).incrementAndGet();

		if (logged <= DETAILED_LOGS) {
			String text;
			try {
				text = details.get();
			} catch (RuntimeException e) {
				text = "details unavailable (" + e + ")";
			}

			logger.warn(PREFIX + "invalid utility " + utility + " for a " + kind + " (case " + logged + " of this kind"
					+ (logged == DETAILED_LOGS ? ", the last one logged in detail" : "")
					+ "), option treated as unavailable. " + text);
		}

		return INVALID_UTILITY;
	}

	/** True for {@link #INVALID_UTILITY}, for sums that contain it, and for invalid numbers. */
	public static boolean isInvalid(double utility) {
		return !(utility > INVALID_UTILITY / 2); // also true for NaN
	}

	/** Invalid utilities of this kind since the last iteration ended. */
	public int getIterationCount(String kind) {
		AtomicInteger count = iterationCounts.get(kind);
		return count == null ? 0 : count.get();
	}

	@Override
	public void notifyIterationEnds(IterationEndsEvent event) {
		if (iterationCounts.isEmpty()) {
			logger.info(PREFIX + "iteration " + event.getIteration() + ": no invalid shuttle utilities");
			return;
		}

		Map<String, Integer> counts = new TreeMap<>();
		iterationCounts.forEach((kind, count) -> counts.put(kind, count.get()));
		iterationCounts.clear();
		logger.warn(PREFIX + "iteration " + event.getIteration()
				+ ": invalid utilities, options treated as unavailable: " + counts);
	}

	/** Mode choice variables of a shuttle or public transport trip (part). */
	static String describe(PtVariables variables) {
		return String.format(Locale.ROOT,
				"in vehicle %.2f min, waiting %.2f min, walking %.2f min, transfers %d, cost %.2f CHF, distance %.2f km",
				variables.inVehicleTime_min, variables.waitingTime_min, variables.accessEgressTime_min,
				variables.numberOfLineSwitches, variables.cost_MU, variables.euclideanDistance_km);
	}

	/**
	 * Modes and durations of the legs, with the values of shuttle and public transport routes that enter the
	 * mode choice. " > " separates legs, " | " marks a stage activity (e.g. changing from shuttle to train).
	 */
	static String describeLegs(List<? extends PlanElement> elements) {
		StringBuilder text = new StringBuilder();
		String separator = "";

		for (PlanElement element : elements) {
			if (element instanceof Activity) {
				separator = " | ";
				continue;
			}

			if (!(element instanceof Leg leg)) {
				continue;
			}

			text.append(text.length() == 0 ? "" : separator).append(leg.getMode()).append(' ')
					.append(seconds(leg.getTravelTime()));
			separator = " > ";

			if (leg.getRoute() instanceof DrtRoute route) {
				StringJoiner values = new StringJoiner(", ", " (", ")");
				values.add("direct " + seconds(route.getDirectRideTime()));
				values.add("max travel " + seconds(route.getTravelTime()));
				values.add("max wait "
						+ (route.getConstraints() == null ? "missing" : seconds(route.getConstraints().getMaxWaitTime())));
				text.append(values);
			} else if (leg.getRoute() instanceof TransitPassengerRoute route && leg.getDepartureTime().isDefined()
					&& route.getBoardingTime().isDefined()) {
				text.append(" (boarding after ")
						.append(seconds(route.getBoardingTime().seconds() - leg.getDepartureTime().seconds())).append(')');
			}
		}

		return text.toString();
	}

	/** Whether a value is present and a valid number, without showing it. */
	static String describeValue(Double value) {
		if (value == null) {
			return "missing";
		}
		return Double.isFinite(value) ? "valid" : "invalid (" + value + ")";
	}

	private static String seconds(OptionalTime time) {
		return time.isDefined() ? seconds(time.seconds()) : "(no time)";
	}

	private static String seconds(double value) {
		return String.format(Locale.ROOT, "%.0f s", value);
	}
}

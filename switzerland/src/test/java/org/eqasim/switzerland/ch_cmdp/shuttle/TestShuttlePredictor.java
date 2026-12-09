package org.eqasim.switzerland.ch_cmdp.shuttle;

import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

/**
 * Expected waiting and riding time of a shuttle ride under our service promise: maximum wait 15 min, maximum
 * travel time 1.5 * direct ride + 10 min.
 */
public class TestShuttlePredictor {
	private static final double MAX_WAIT = 900.0;

	private static double maxTravelTime(double direct) {
		return 1.5 * direct + 600.0;
	}

	private static double[] waitAndRide(double direct, double share) {
		return ShuttlePredictor.expectedWaitAndRide(direct, maxTravelTime(direct), MAX_WAIT, share);
	}

	@Test
	public void testShortRide() {
		// 10 min direct: slack 15 min. Half of it (7.5 min) is expected delay, all of it spent waiting.
		assertArrayEquals(new double[] { 450.0, 600.0 }, waitAndRide(600.0, 0.5), 1e-9);
		// Arrival at the latest time allowed: the whole slack, 15 min, is waiting
		assertArrayEquals(new double[] { 900.0, 600.0 }, waitAndRide(600.0, 1.0), 1e-9);
		// No delay at all
		assertArrayEquals(new double[] { 0.0, 600.0 }, waitAndRide(600.0, 0.0), 1e-9);
	}

	@Test
	public void testLongRide() {
		// 50 min direct: slack 35 min. Waiting stops at the maximum wait (15 min), the rest is a detour.
		assertArrayEquals(new double[] { 900.0, 3000.0 + 1200.0 }, waitAndRide(3000.0, 1.0), 1e-9);
	}

	@Test
	public void testNoSlack() {
		// Maximum travel time below the direct ride (cannot happen with our promise): no delay
		assertArrayEquals(new double[] { 0.0, 600.0 },
				ShuttlePredictor.expectedWaitAndRide(600.0, 500.0, MAX_WAIT, 0.5), 1e-9);
	}
}

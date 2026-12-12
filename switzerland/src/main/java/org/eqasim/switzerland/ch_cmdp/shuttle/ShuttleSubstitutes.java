package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.controler.events.IterationEndsEvent;
import org.matsim.core.controler.listener.IterationEndsListener;

import com.google.inject.Inject;

/**
 * Counts, per iteration, the travellers whose shuttle request was rejected, by what happened next: a substitute
 * trip with public transport or on foot (see {@link ShuttleSubstituteTrip}), or, if no route was found, the abort
 * of the rest of the day as before. Writes one row per iteration, shuttle mode, trip mode and outcome to
 * {@value #FILE} in the output folder and logs a summary line. No person ids: the events hold the rejections with
 * their travellers.
 */
public class ShuttleSubstitutes implements IterationEndsListener {
	public static final String FILE = "shuttle_substitutes.csv";
	public static final String ABORTED = "aborted";

	private static final Logger logger = LogManager.getLogger(ShuttleSubstitutes.class);
	private static final String PREFIX = "[ShuttleSubstitutes] ";

	private final OutputDirectoryHierarchy outputDirectory;
	private final Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();
	private boolean headerWritten = false;

	@Inject
	public ShuttleSubstitutes(OutputDirectoryHierarchy outputDirectory) {
		this.outputDirectory = outputDirectory;
	}

	/**
	 * @param drtMode  shuttle mode of the rejected request
	 * @param tripMode routing mode of the trip (the shuttle mode, or its feeder mode)
	 * @param outcome  {@link ShuttleSubstituteTrip.Kind#label()} or {@link #ABORTED}
	 */
	public void record(String drtMode, String tripMode, String outcome) {
		counts.computeIfAbsent(drtMode + ";" + tripMode + ";" + outcome, k -> new AtomicInteger()).incrementAndGet();
	}

	/** Counts of this iteration so far, by "drt mode;trip mode;outcome". */
	public Map<String, Integer> snapshot() {
		Map<String, Integer> result = new TreeMap<>();
		counts.forEach((key, count) -> result.put(key, count.get()));
		return result;
	}

	@Override
	public void notifyIterationEnds(IterationEndsEvent event) {
		Map<String, Integer> iterationCounts = snapshot();
		counts.clear();

		if (iterationCounts.isEmpty()) {
			logger.info(PREFIX + "iteration " + event.getIteration() + ": no rejected shuttle request");
		} else {
			logger.info(PREFIX + "iteration " + event.getIteration()
					+ ": rejected travellers by shuttle mode;trip mode;outcome: " + iterationCounts);
		}

		write(event.getIteration(), iterationCounts);
	}

	private void write(int iteration, Map<String, Integer> iterationCounts) {
		Path path = Path.of(outputDirectory.getOutputFilename(FILE));
		try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
				headerWritten ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING,
				StandardOpenOption.WRITE)) {
			if (!headerWritten) {
				writer.write("iteration;drt_mode;trip_mode;outcome;travellers\n");
				headerWritten = true;
			}
			for (Map.Entry<String, Integer> entry : iterationCounts.entrySet()) {
				writer.write(iteration + ";" + entry.getKey() + ";" + entry.getValue() + "\n");
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}

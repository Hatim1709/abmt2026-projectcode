package org.eqasim.switzerland.ch_cmdp.shuttle;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.Population;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.contribs.discrete_mode_choice.model.DiscreteModeChoiceModel;
import org.matsim.contribs.discrete_mode_choice.replanning.DiscreteModeChoiceAlgorithm;
import org.matsim.contribs.discrete_mode_choice.replanning.TripListConverter;
import org.matsim.core.config.groups.ControllerConfigGroup;
import org.matsim.core.config.groups.GlobalConfigGroup;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.controler.events.BeforeMobsimEvent;
import org.matsim.core.controler.listener.BeforeMobsimListener;
import org.matsim.core.router.TripStructureUtils;

import com.google.inject.Inject;
import com.google.inject.Provider;

/**
 * Closes the waiting rule's leak (decision 5 of 12 December). The rule ({@link WaitRuleConstraint}) acts inside the
 * mode choice only, so two kinds of plans never meet it: routes from iteration 0 kept by agents not picked for mode
 * choice since, and routes from ReRoute, which routes public transport again at the planned times. In the old Le
 * Locle runs they left 46 long planned first waits.
 *
 * <p>Before every mobsim this listener checks each selected plan's trips with the rule (same limits, same exemption
 * of trips from or to "outside" and "border"). From the first iteration after replanning on, each plan that breaks
 * it goes through the mode choice once, as in the DiscreteModeChoice strategy and with all its constraints, the rule
 * included; the plan is changed in place (eqasim keeps one plan per agent). Iteration 0 runs the initial plans as
 * they are and is only counted. With {@link WaitRuleConfigGroup#fixBypassingPlans} false, every iteration is only
 * counted.
 *
 * <p>Counts per iteration go to {@value #FILE} in the output folder and to the log, no ids: plans checked, plans and
 * trips breaking the rule, plans sent to the mode choice, of which fixed, still breaking, or without a feasible
 * choice (left unchanged).
 */
public class WaitRuleLeakCheck implements BeforeMobsimListener {
	public static final String FILE = "wait_rule_check.csv";

	private static final Logger logger = LogManager.getLogger(WaitRuleLeakCheck.class);
	private static final String PREFIX = "[WaitRuleLeakCheck] ";

	private final Population population;
	private final double maxFirstWait_s;
	private final double maxTransferWait_s;
	private final boolean fix;
	private final Supplier<DiscreteModeChoiceModel> modelSupplier;
	private final Supplier<TripListConverter> converterSupplier;
	private final int threads;
	private final int firstIteration;
	private final long randomSeed;
	private final Supplier<Path> outputFile;
	private boolean headerWritten = false;

	/** Counts of one iteration. */
	public record Counts(int plansChecked, int plansBreaking, int tripsBreaking, int sentToModeChoice, int fixed,
			int stillBreaking, int noFeasibleChoice) {
	}

	@Inject
	public WaitRuleLeakCheck(Population population, WaitRuleConfigGroup config,
			Provider<DiscreteModeChoiceModel> modelProvider, Provider<TripListConverter> converterProvider,
			GlobalConfigGroup global, ControllerConfigGroup controller, OutputDirectoryHierarchy outputDirectory) {
		this(population, config.maxFirstWait_min * 60.0, config.maxTransferWait_min * 60.0, config.fixBypassingPlans,
				modelProvider::get, converterProvider::get, global.getNumberOfThreads(),
				controller.getFirstIteration(), global.getRandomSeed(),
				() -> Path.of(outputDirectory.getOutputFilename(FILE)));
	}

	public WaitRuleLeakCheck(Population population, double maxFirstWait_s, double maxTransferWait_s, boolean fix,
			Supplier<DiscreteModeChoiceModel> modelSupplier, Supplier<TripListConverter> converterSupplier,
			int threads, int firstIteration, long randomSeed, Supplier<Path> outputFile) {
		this.population = population;
		this.maxFirstWait_s = maxFirstWait_s;
		this.maxTransferWait_s = maxTransferWait_s;
		this.fix = fix;
		this.modelSupplier = modelSupplier;
		this.converterSupplier = converterSupplier;
		this.threads = Math.max(1, threads);
		this.firstIteration = firstIteration;
		this.randomSeed = randomSeed;
		this.outputFile = outputFile;
	}

	/** Number of trips of the plan that break the rule (trips from or to "outside" or "border" are exempt). */
	public int breakingTrips(Plan plan) {
		int count = 0;
		for (TripStructureUtils.Trip trip : TripStructureUtils.getTrips(plan)) {
			if (WaitRuleConstraint.fixedMode(trip.getOriginActivity())
					|| WaitRuleConstraint.fixedMode(trip.getDestinationActivity())) {
				continue;
			}
			if (!WaitRuleConstraint.isAllowed(trip.getTripElements(), maxFirstWait_s, maxTransferWait_s)) {
				count++;
			}
		}
		return count;
	}

	@Override
	public void notifyBeforeMobsim(BeforeMobsimEvent event) {
		Counts counts = check(event.getIteration());

		logger.info(PREFIX + "iteration " + event.getIteration() + ": " + counts.plansChecked() + " plans checked, "
				+ counts.plansBreaking() + " break the waiting rule (" + counts.tripsBreaking() + " trips); "
				+ counts.sentToModeChoice() + " sent to the mode choice: " + counts.fixed() + " fixed, "
				+ counts.stillBreaking() + " still breaking, " + counts.noFeasibleChoice()
				+ " without a feasible choice");

		write(event.getIteration(), counts);
	}

	/** Checks all selected plans and, if this iteration fixes, sends the breaking ones to the mode choice once. */
	public Counts check(int iteration) {
		List<Plan> breaking = new ArrayList<>();
		int checked = 0;
		int trips = 0;

		for (Person person : population.getPersons().values()) {
			Plan plan = person.getSelectedPlan();
			if (plan == null) {
				continue;
			}
			checked++;
			int n = breakingTrips(plan);
			if (n > 0) {
				breaking.add(plan);
				trips += n;
			}
		}

		if (!fix || iteration <= firstIteration || breaking.isEmpty()) {
			return new Counts(checked, breaking.size(), trips, 0, 0, 0, 0);
		}

		int[] outcomes = fixPlans(breaking, iteration);
		return new Counts(checked, breaking.size(), trips, breaking.size(), outcomes[0], outcomes[1], outcomes[2]);
	}

	/** @return fixed, still breaking, no feasible choice */
	private int[] fixPlans(List<Plan> plans, int iteration) {
		int workers = Math.min(threads, plans.size());
		ExecutorService executor = Executors.newFixedThreadPool(workers);
		try {
			List<Future<int[]>> futures = new ArrayList<>();
			for (int w = 0; w < workers; w++) {
				final int worker = w;
				futures.add(executor.submit(() -> {
					// one model per thread, as in the replanning; the choices do not depend on the thread
					DiscreteModeChoiceModel model = modelSupplier.get();
					TripListConverter converter = converterSupplier.get();
					int[] result = new int[3];
					for (int i = worker; i < plans.size(); i += workers) {
						Plan plan = plans.get(i);
						PopulationFactory factory = population.getFactory();
						Random random = new Random(randomSeed + 1_000_003L * iteration
								+ plan.getPerson().getId().toString().hashCode());
						try {
							new DiscreteModeChoiceAlgorithm(random, model, factory, converter).run(plan);
						} catch (IllegalStateException e) {
							if (!(e.getCause() instanceof DiscreteModeChoiceModel.NoFeasibleChoiceException)) {
								throw e;
							}
							result[2]++; // no feasible choice (fallbackBehaviour EXCEPTION): plan unchanged
							continue;
						}
						result[breakingTrips(plan) == 0 ? 0 : 1]++;
					}
					return result;
				}));
			}

			int[] total = new int[3];
			for (Future<int[]> future : futures) {
				int[] result = future.get();
				for (int k = 0; k < 3; k++) {
					total[k] += result[k];
				}
			}
			return total;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		} catch (ExecutionException e) {
			throw new IllegalStateException(e.getCause());
		} finally {
			executor.shutdown();
		}
	}

	private void write(int iteration, Counts counts) {
		Path path = outputFile.get();
		try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
				headerWritten ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING,
				StandardOpenOption.WRITE)) {
			if (!headerWritten) {
				writer.write("iteration;plans_checked;plans_breaking;trips_breaking;sent_to_mode_choice;fixed;"
						+ "still_breaking;no_feasible_choice\n");
				headerWritten = true;
			}
			writer.write(iteration + ";" + counts.plansChecked() + ";" + counts.plansBreaking() + ";"
					+ counts.tripsBreaking() + ";" + counts.sentToModeChoice() + ";" + counts.fixed() + ";"
					+ counts.stillBreaking() + ";" + counts.noFeasibleChoice() + "\n");
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}

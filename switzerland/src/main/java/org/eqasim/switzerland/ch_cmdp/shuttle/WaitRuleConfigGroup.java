package org.eqasim.switzerland.ch_cmdp.shuttle;

import org.matsim.core.config.Config;
import org.matsim.core.config.ReflectiveConfigGroup;

/**
 * Waiting rule (decision 3 of the consolidation, 11-12 December 2026): a public transport connection (also the
 * train part of a shuttle + train trip) whose wait before the first vehicle or at a transfer is longer than the
 * limit is not offered to the mode choice. The Swiss public transport utility values waiting very little (-0.02
 * per 10 minutes) and departure times are fixed, so without the rule agents accept waits of several hours.
 *
 * <p>Applies to the reference run and the shuttle runs alike. Its presence in the config switches
 * {@link WaitRuleModule} on; {@link RunAdaptConfigForShuttle} adds it with --wait-rule-min.
 */
public class WaitRuleConfigGroup extends ReflectiveConfigGroup {
	public static final String GROUP_NAME = "waitRule";

	public WaitRuleConfigGroup() {
		super(GROUP_NAME);
	}

	@Parameter
	@Comment("Longest wait before the first public transport vehicle in minutes")
	public double maxFirstWait_min = 60.0;

	@Parameter
	@Comment("Longest wait at a transfer between two public transport vehicles (or from a shuttle to the train) in "
			+ "minutes; 0 or less = transfers not checked")
	public double maxTransferWait_min = 60.0;

	@Parameter
	@Comment("Before every mobsim, plans whose routes break the rule (kept from iteration 0 or from ReRoute, which "
			+ "bypass the mode choice) go through the mode choice once, from the first iteration after replanning on "
			+ "(WaitRuleLeakCheck). false = only count them. The counts go to wait_rule_check.csv either way.")
	public boolean fixBypassingPlans = true;

	public static WaitRuleConfigGroup get(Config config) {
		return (WaitRuleConfigGroup) config.getModules().get(GROUP_NAME);
	}
}

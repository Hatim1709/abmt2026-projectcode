package org.eqasim.switzerland.ch_cmdp.shuttle;

import org.eqasim.core.simulation.mode_choice.AbstractEqasimExtension;

import com.google.inject.Singleton;

/**
 * Binds the waiting rule's constraint and the check of plans that bypass it ({@link WaitRuleLeakCheck}); active only
 * when the config has the "waitRule" group.
 */
public class WaitRuleModule extends AbstractEqasimExtension {
	@Override
	protected void installEqasimExtension() {
		bindTripConstraintFactory(WaitRuleConstraint.NAME).to(WaitRuleConstraint.Factory.class);

		bind(WaitRuleLeakCheck.class).in(Singleton.class);
		addControllerListenerBinding().to(WaitRuleLeakCheck.class);
	}
}

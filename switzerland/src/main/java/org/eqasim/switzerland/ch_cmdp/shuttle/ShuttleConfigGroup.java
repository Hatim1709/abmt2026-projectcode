package org.eqasim.switzerland.ch_cmdp.shuttle;

import org.matsim.core.config.Config;
import org.matsim.core.config.ReflectiveConfigGroup;

/**
 * Settings of the Entre-deux-Lacs shuttle that the standard DRT and feeder config groups do not cover.
 *
 * <p>The shuttle itself is a MATSim DRT service (config group "multiModeDrt", mode {@link #mode}): stops,
 * service promise and fleet are set there. Trips that combine the shuttle with the train use eqasim's feeder
 * mode (config group "multiModeFeederDrt", mode {@link #feederMode}). {@link RunAdaptConfigForShuttle} writes all
 * three groups into a config; the group's presence switches the {@link ShuttleModule} on.
 */
public class ShuttleConfigGroup extends ReflectiveConfigGroup {
	public static final String GROUP_NAME = "shuttle";

	public ShuttleConfigGroup() {
		super(GROUP_NAME);
	}

	@Parameter
	@Comment("DRT mode of the shuttle, used for shuttle-only trips")
	public String mode = "shuttle";

	@Parameter
	@Comment("Feeder mode: shuttle to or from a railway station combined with public transport; empty = no feeder mode")
	public String feederMode = "shuttle_feeder";

	@Parameter
	@Comment("Many to few: a shuttle-only trip must start or end at a hub (stop attribute 'hub' in the DRT stops file)")
	public boolean useHubRule = true;

	@Parameter
	@Comment("Fare of a shuttle-only trip in CHF at full price (Onde Verte single ticket, 1-2 zones)")
	public double fare_CHF = 4.40;

	@Parameter
	@Comment("Fare of a shuttle-only trip in CHF with a half-fare card or up to age 16 (Onde Verte, 1-2 zones)")
	public double fareHalf_CHF = 2.30;

	@Parameter
	@Comment("Extra charge in CHF on every shuttle ride, also on feeder trips and with travel passes (sensitivity test)")
	public double surcharge_CHF = 0.0;

	@Parameter
	@Comment("Expected delay as a share of the slack the service promise allows: 0 = direct ride without waiting, "
			+ "1 = arrival at the latest time allowed. The slack is spent on waiting first, up to the maximum wait.")
	public double delayShare = 0.5;

	@Parameter
	@Comment("Constant added to the shuttle's utility, once per shuttle ride (also in shuttle + train trips); "
			+ "0 = the shuttle is valued exactly like public transport")
	public double alpha_u = 0.0;

	@Parameter
	@Comment("Shuttle + train trips: value the wait at the station, from the shuttle's expected arrival to the "
			+ "train's departure, like a public transport transfer wait (eqasim leaves out the wait before the first "
			+ "public transport vehicle)")
	public boolean valueStationWait = true;

	@Parameter
	@Comment("Shuttle + train trips: value each change between the shuttle and the train like a change between two "
			+ "public transport lines (line switch). eqasim values the shuttle and the train parts separately, so the "
			+ "change is otherwise free, while bus + train pays for it")
	public boolean valueTransfer = true;

	public static ShuttleConfigGroup get(Config config) {
		return (ShuttleConfigGroup) config.getModules().get(GROUP_NAME);
	}
}

package org.eqasim.switzerland.ch_cmdp.shuttle;

import org.matsim.core.config.ReflectiveConfigGroup;

/**
 * Settings of one shuttle service (parameter set "service" of the "shuttle" config group) that the standard DRT
 * and feeder config groups do not cover.
 *
 * <p>Each service is a MATSim DRT mode ({@link #mode}: stops, service promise and fleet in "multiModeDrt") and,
 * optionally, an eqasim feeder mode ({@link #feederMode}: shuttle to or from a railway station combined with public
 * transport, in "multiModeFeederDrt"). Several services can run in one simulation (ABMT 2026, group 1:
 * Entre-deux-Lacs and Le Locle); each has its own modes and its own constant.
 */
public class ShuttleServiceConfigGroup extends ReflectiveConfigGroup {
	public static final String SET_NAME = "service";

	public ShuttleServiceConfigGroup() {
		super(SET_NAME);
	}

	@Parameter
	@Comment("Short name of the service, used in logs")
	public String name = "shuttle";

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
	@Comment("Fares from the Swiss public transport fare calculator, zone-exact: the shuttle ride is priced like a "
			+ "public transport ride between its stops, counting the zones its road path passes through, and a shuttle "
			+ "+ train trip as one ticket. false = flat fare (fare_CHF, fareHalf_CHF) as in the first Entre-deux-Lacs runs")
	public boolean zoneFares = true;

	@Parameter
	@Comment("Flat fare of a shuttle-only trip in CHF at full price, only if zoneFares = false (Onde Verte, 1-2 zones)")
	public double fare_CHF = 4.40;

	@Parameter
	@Comment("Flat fare of a shuttle-only trip in CHF with a half-fare card or up to age 16, only if zoneFares = false")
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
			+ "train's departure, like a public transport transfer wait")
	public boolean valueStationWait = true;

	@Parameter
	@Comment("Shuttle + train trips: value each change between the shuttle and the train like a change between two "
			+ "public transport lines (line switch)")
	public boolean valueTransfer = true;

	public boolean hasFeeder() {
		return feederMode != null && !feederMode.isEmpty();
	}
}

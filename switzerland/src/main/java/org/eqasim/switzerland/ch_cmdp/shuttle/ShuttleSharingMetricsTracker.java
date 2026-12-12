package org.eqasim.switzerland.ch_cmdp.shuttle;

import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEvent;
import org.matsim.contrib.drt.sharingmetrics.SharingMetricsTracker;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeModule;

/**
 * DRT's sharing tracker for one shuttle mode only.
 *
 * DRT (2025w33) registers one SharingMetricsTracker per DRT mode as an event handler, but the tracker does not
 * check the mode of the events it receives. With two shuttles in one run, each mode's
 * drt_sharing_metrics_&lt;mode&gt;.csv therefore counted the rides of both (first combined batch, 12 December 2026:
 * both files byte-identical, nTotal = rides of both shuttles). This tracker passes on only the events of its own
 * mode; everything else is DRT's code. The fleets have distinct vehicle ids, so the pooled share of both shuttles
 * together was right before; only the split per shuttle was missing.
 */
public class ShuttleSharingMetricsTracker extends SharingMetricsTracker {
	private final String mode;

	public ShuttleSharingMetricsTracker(String mode) {
		this.mode = mode;
	}

	@Override
	public void handleEvent(DrtRequestSubmittedEvent event) {
		if (mode.equals(event.getMode())) {
			super.handleEvent(event);
		}
	}

	@Override
	public void handleEvent(PassengerPickedUpEvent event) {
		if (mode.equals(event.getMode())) {
			super.handleEvent(event);
		}
	}

	@Override
	public void handleEvent(PassengerDroppedOffEvent event) {
		if (mode.equals(event.getMode())) {
			super.handleEvent(event);
		}
	}

	/**
	 * Binds this tracker for one shuttle mode in place of DRT's. Installed from ShuttleModule, which eqasim adds as
	 * an overriding module after DRT's MultiModeDrtModule, so this binding replaces DRT's; DRT's event handler
	 * binding and its controller listener (which writes the file) both look the tracker up by this key.
	 */
	public static class Module extends AbstractDvrpModeModule {
		public Module(String mode) {
			super(mode);
		}

		@Override
		public void install() {
			String mode = getMode();
			bindModal(SharingMetricsTracker.class)
					.toProvider(modalProvider(getter -> new ShuttleSharingMetricsTracker(mode))).asEagerSingleton();
		}
	}
}

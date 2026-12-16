package com.google.android.libraries.launcherclient;

/**
 * Out-of-band launch-relay extension to the {@link ILauncherOverlayCallback} protocol,
 * negotiated only by transaction behavior (no AIDL change, no capability handshake).
 *
 * <p>A patched feed provider sends {@link #TRANSACTION_LAUNCH_INTENT_RELAY} on the overlay
 * callback binder with payload: interface token + a Bundle carrying the Intent under
 * {@link #KEY_INTENT} and (optionally) the provider's launch options under
 * {@code gdiscover_relay_options}. The launcher acknowledges with no-exception + int
 * (1 = launched); anything else makes the provider fall back to launching directly.
 *
 * <p>Unsupported launchers never claim the transaction code, and the interface-token check
 * rejects any future protocol collision, so the extension is inert for everyone else.
 * Keep in sync with the GSA side of this protocol (gdiscover-revanced's
 * QprLauncherRelayPatch).
 */
final class FeedRelay {
    /**
     * Beyond every provider-defined callback code (observed in Google App 17.32/17.83:
     * 1 = scroll, 2 = status, 3 = bundle).
     */
    static final int TRANSACTION_LAUNCH_INTENT_RELAY = 30;

    static final String KEY_INTENT = "gdiscover_relay_intent";

    /**
     * The provider's launch options ride along under {@code gdiscover_relay_options} but are
     * deliberately never read: they can carry the provider's own display/surface state,
     * which is exactly what gets direct launches blocked on Android 17 QPR2.
     */
    static final String KEY_OPTIONS = "gdiscover_relay_options";

    private FeedRelay() {
    }
}

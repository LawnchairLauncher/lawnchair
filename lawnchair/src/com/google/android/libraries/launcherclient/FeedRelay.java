package com.google.android.libraries.launcherclient;

/**
 * Out-of-band launch-relay extension to the {@link ILauncherOverlayCallback} protocol, negotiated by
 * transaction behavior alone: no AIDL change, no capability handshake, inert for unpatched providers.
 * Mirrored on the provider side by patched Google App builds.
 */
final class FeedRelay {
    /** Beyond every provider-defined code: Google App 17.32/17.83 use 1 (scroll), 2, 3. */
    static final int TRANSACTION_LAUNCH_INTENT_RELAY = 30;

    static final String KEY_INTENT = "gdiscover_relay_intent";

    /**
     * Sent by providers but deliberately never read: launch options carry the display state that
     * gets direct launches blocked on Android 17 QPR2.
     */
    static final String KEY_OPTIONS = "gdiscover_relay_options";

    private FeedRelay() {
    }
}

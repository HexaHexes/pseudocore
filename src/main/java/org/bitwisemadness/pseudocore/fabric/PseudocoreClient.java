//? if fabric {
/*package org.bitwisemadness.pseudocore.fabric;

import net.fabricmc.api.ClientModInitializer;

/^*
 * The fabric client entrypoint: the orb tint registration and the
 * empty/filled model predicate. Kept to one call so the client surface
 * stays behind a distribution boundary a dedicated server never crosses.
 ^/
public final class PseudocoreClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        org.bitwisemadness.pseudocore.client.PseudocoreClientEvents.register();
    }
}
*///?}

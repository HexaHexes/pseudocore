//? if fabric {
/*package org.bitwisemadness.pseudocore.fabric;

import com.mojang.logging.LogUtils;
import net.fabricmc.api.ModInitializer;
import org.bitwisemadness.pseudocore.config.PseudocoreConfig;
import org.bitwisemadness.pseudocore.event.PseudocoreEvents;
import org.bitwisemadness.pseudocore.registry.ModDataComponents;
import org.bitwisemadness.pseudocore.registry.ModGameRules;
import org.bitwisemadness.pseudocore.registry.ModItems;
import org.slf4j.Logger;

/^*
 * The fabric entrypoint: the config override layer, the capture/release
 * loop's loader-neutral surface (the data component and the vanilla metal
 * tiers register straight into the vanilla registries, the gamerules
 * register through the vanilla API, the capture hooks through
 * UseEntityCallback), and the Tensura bridges.
 ^/
public final class PseudocoreFabric implements ModInitializer {

    private static final Logger LOGGER = LogUtils.getLogger();

    @Override
    public void onInitialize() {
        PseudocoreConfig.register();
        ModDataComponents.register();
        ModGameRules.register();
        ModItems.register();
        PseudocoreEvents.register();
        LOGGER.info("Pseudocore (fabric) initialized - the capture/release loop");
    }
}

*///?}
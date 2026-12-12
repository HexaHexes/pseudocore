package org.bitwisemadness.pseudocore;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The mod's identity constants, shared by both loaders: the neoforge
 * entrypoint ({@code @Mod(PseudocoreConstants.MOD_ID)}), the fabric
 * entrypoint, the registries and the bridges all read from here, so a
 * rename touches exactly one file plus gradle.properties.
 */
public final class PseudocoreConstants {

    public static final String MOD_ID = "pseudocore";
    public static final Logger LOGGER = LoggerFactory.getLogger("Pseudocore");

    private PseudocoreConstants() {
    }
}

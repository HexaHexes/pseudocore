package org.bitwisemadness.pseudocore.registry;

import net.minecraft.core.component.DataComponentType;
//? if neoforge {
import net.minecraft.core.registries.Registries;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
//?} else {
/*
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
*///?}
import org.bitwisemadness.pseudocore.item.component.ContainedMobComponent;

/**
 * The mod's data components: the contained-mob record the capture stores.
 *
 * <p>NeoForge registers through its DeferredRegister (the mod bus wires it
 * from the entrypoint); Fabric registers directly into the vanilla registry
 * from this class's static init, which the fabric entrypoint's class load
 * reaches before any use.</p>
 */
public final class ModDataComponents {

    //? if neoforge {
    public static final DeferredRegister.DataComponents DATA_COMPONENTS =
            DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, "pseudocore");

    public static final DeferredHolder<DataComponentType<?>, DataComponentType<ContainedMobComponent>> CONTAINED_MOB =
            DATA_COMPONENTS.registerComponentType("contained_mob", builder -> builder
                    .persistent(ContainedMobComponent.CODEC)
                    .networkSynchronized(ContainedMobComponent.STREAM_CODEC));

    public static void register() {
    }
    //?} else {
    /*
    // The holder shape mirrors the neoforge DeferredHolder's get(), so the
    // consumers' calls work unchanged.
    public static final class Holder {
        private final DataComponentType<ContainedMobComponent> type;

        private Holder(DataComponentType<ContainedMobComponent> type) {
            this.type = net.minecraft.core.Registry.register(
                    BuiltInRegistries.DATA_COMPONENT_TYPE,
                    ResourceLocation.fromNamespaceAndPath("pseudocore", "contained_mob"), type);
        }

        public DataComponentType<ContainedMobComponent> get() {
            return type;
        }
    }

    public static final Holder CONTAINED_MOB = new Holder(
            DataComponentType.<ContainedMobComponent>builder()
                    .persistent(ContainedMobComponent.CODEC)
                    .networkSynchronized(ContainedMobComponent.STREAM_CODEC)
                    .build());

    public static void register() {
        // Forces the Holder's static init, which registers the type into the
        // vanilla registry before it freezes - the fabric-timed counterpart
        // of the mod-bus wiring.
        if (CONTAINED_MOB.get() == null) {
            throw new IllegalStateException("contained_mob did not register");
        }
    }
    *///?}

    private ModDataComponents() {
    }
}

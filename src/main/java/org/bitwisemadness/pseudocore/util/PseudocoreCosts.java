//? if neoforge {
package org.bitwisemadness.pseudocore.util;

import java.util.Optional;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.bitwisemadness.abilitycore.BuiltinResources;
import org.bitwisemadness.abilitycore.api.Affordability;
import org.bitwisemadness.abilitycore.api.ResourceConsumers;
import org.bitwisemadness.abilitycore.api.ResourceProviders;
import org.bitwisemadness.pseudocore.Pseudocore;
import org.bitwisemadness.pseudocore.config.PseudocoreConfig;
import org.bitwisemadness.pseudocore.registry.ModEnchantments;

/**
 * The capture economy (#159): one cost function for the three "mob goes
 * into a core" verbs - capture, recall and death-preserve - with two
 * backends.
 *
 * <p>With Tensura installed the cost is the mob's <b>EP</b>, split
 * evenly between <b>MP (magicule)</b> and <b>AP (aura)</b> by default
 * (#165), or moved wholly to one pool by the {@code warriors_aura} /
 * {@code wizards_magicules} enchantments. Without it the cost is vanilla
 * <b>XP points</b> at the mob's {@code max HP x captureCost.xpPerMobHp}.
 * {@code core_efficiency} discounts either backend (15% per level, six
 * levels = 90% off), so the reduction enchantment works on any server
 * while the pool pair stays Tensura-only. Release and the clear gesture
 * never call this class.</p>
 *
 * <p><b>Payment routing (the payment-switch family):</b> a payment
 * enchantment switches the <em>wallet</em> while the price stays the
 * reduction-scaled cost - the charge then runs through Ability Core's
 * provider/consumer pair (validate-then-charge), falling back to the
 * native paths whenever the pair is not registered. Each payment
 * enchantment's price shape is its own configured curve
 * ({@link ScalingCurves}: linear by default, quadratic available,
 * custom types declarable), bent into the mob scale before the wallet's
 * factor and the reduction apply. Every core query
 * sits behind {@link AbilityCoreBridge#seamUsable()}, so no core class
 * is touched when the library is absent - and without it the payment
 * switches do not ship at all (their JSON conditions).
 * Foreign pairs the charge can route to invert through core's refund
 * contract (#110): the exact charged snapshot goes back to the pair's
 * own owner, with the local mirrors kept only as core's fallback.</p>
 *
 * <p>Nothing here throws: an unreadable pool, a missing enchantment or a
 * mob without EP degrade to a zero cost rather than a refusal, because
 * "no economy in this environment" must stay playable.</p>
 */
public final class PseudocoreCosts {

    /** Per level, so level VI = 90% off and a cast is never free. */
    public static final double REDUCTION_PER_LEVEL = CaptureCostMath.REDUCTION_PER_LEVEL;

    /** The reduction enchantment's maximum level (#159's linear table). */
    public static final int MAX_REDUCTION_LEVELS = CaptureCostMath.MAX_REDUCTION_LEVELS;

    /** The XP backend's default per-HP multiplier (#159), also the config default. */
    public static final int DEFAULT_XP_PER_MOB_HP = CaptureCostMath.DEFAULT_XP_PER_MOB_HP;

    /** One payment level per five points of the mob's health (the levels route). */
    private static final double MOB_HP_PER_LEVEL = 5.0D;

    /** What routed payments pass to core's pair as their origin (diagnostics only). */
    private static final ResourceLocation PAYMENT_ID =
            ResourceLocation.fromNamespaceAndPath(Pseudocore.MOD_ID, "capture");

    /** The snapshot this thread last charged, handed to core's refund (#110). */
    private static final ThreadLocal<Affordability> LAST_CHARGED = new ThreadLocal<>();

    private PseudocoreCosts() {
    }

    /** The pure math lives in {@link CaptureCostMath}, which junit pins directly. */
    public static double reductionFor(int level) {
        return CaptureCostMath.reductionFor(level);
    }

    /** The MP/EP backend's final cost, after reduction. */
    public static double epCost(double mobEp, int reductionLevel) {
        return CaptureCostMath.epCost(mobEp, reductionLevel);
    }

    /** The XP backend's cost in whole experience points (#159). */
    public static long xpCost(double mobMaxHealth, double xpPerMobHp, int reductionLevel) {
        return CaptureCostMath.xpCost(mobMaxHealth, xpPerMobHp, reductionLevel);
    }

    /**
     * Charge one "mob goes in" verb (#159). Returns empty when the cost
     * was charged (or was zero), or the message to show the player when
     * their pool is short - in which case nothing is consumed and the
     * caller must refuse the verb.
     *
     * @param player who pays; also the enchantment carrier's owner
     * @param mob    the mob going in (EP or max HP basis)
     * @param core   the core being filled (its enchantments decide the
     *               reduction and the pool)
     */
    public static Optional<Component> charge(ServerPlayer player, LivingEntity mob, ItemStack core) {
        var registries = player.level().registryAccess();
        int reduction = ModEnchantments.levelOf(registries, core, ModEnchantments.CORE_EFFICIENCY);
        String resource = routedResource(registries, core);
        String curve = curveFor(registries, core);
        if (resource != null) {
            return chargeRouted(player, mob, resource, curve, reduction);
        }
        if (!TensuraBridge.isLoaded()) {
            // The XP fallback is the default wallet, not a payment
            // enchantment's - no curve governs it.
            return chargeXp(player, mob, reduction);
        }
        return chargeMp(player, mob, core, curve, reduction);
    }

    /**
     * The governing payment enchantment's curve (same precedence as the
     * wallet choice), or linear when no payment enchantment rules the
     * core - so every default price keeps today's straight proportion.
     */
    private static String curveFor(HolderLookup.Provider registries, ItemStack core) {
        if (ModEnchantments.has(registries, core, ModEnchantments.PRANAS_BREATH)) {
            return PseudocoreConfig.paymentCurve("pranas_breath");
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.GOURMETS_HUNGER)) {
            return PseudocoreConfig.paymentCurve("gourmets_hunger");
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.EXPERIENCEDS_TEACHINGS)) {
            return PseudocoreConfig.paymentCurve("experienceds_teachings");
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.WARRIORS_AURA)) {
            return PseudocoreConfig.paymentCurve("warriors_aura");
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.WIZARDS_MAGICULES)) {
            return PseudocoreConfig.paymentCurve("wizards_magicules");
        }
        return ScalingCurves.LINEAR;
    }

    /**
     * The wallet's shaped scale: its curve over the raw mob scale, at the
     * configured reference. An unknown curve name degrades to linear with
     * a warning - a config typo must never refuse a capture. Package
     * visibility so the fixtures pin the shapes.
     */
    static double shaped(String curveName, double rawScale) {
        var curve = ScalingCurves.get(curveName);
        if (curve.isEmpty()) {
            Pseudocore.LOGGER.warn("Unknown payment curve '{}' - pricing linearly", curveName);
            curve = ScalingCurves.get(ScalingCurves.LINEAR);
        }
        return curve.orElseThrow().apply(rawScale, PseudocoreConfig.paymentCurveReference());
    }

    /** The EP basis under the wallet's curve, then the reduction (linear = {@link #epCost}). */
    private static double shapedEp(String curve, double ep, int reduction) {
        return shaped(curve, ep) * (1.0D - reductionFor(reduction));
    }

    /**
     * The payment enchantment's resource, or null for the native split: a
     * payment switch picks its core pair outright, and the pool
     * pair picks {@code tensura:aura}/{@code tensura:magicule} - but only
     * while those consumers are registered (core's pairing rule), falling
     * back to the native pool write exactly as before. Every core query
     * sits behind {@link AbilityCoreBridge#seamUsable()}, so an absent or
     * old Ability Core is never asked a question it cannot answer; without
     * core the payment switches do not ship at all (JSON conditions).
     */
    static String routedResource(HolderLookup.Provider registries, ItemStack core) {
        if (!AbilityCoreBridge.seamUsable()) {
            return null;
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.PRANAS_BREATH)
                && pair(BuiltinResources.HEALTH)) {
            return BuiltinResources.HEALTH;
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.GOURMETS_HUNGER)
                && pair(BuiltinResources.HUNGER)) {
            return BuiltinResources.HUNGER;
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.EXPERIENCEDS_TEACHINGS)
                && pair(BuiltinResources.EXPERIENCE_POINTS)) {
            return BuiltinResources.EXPERIENCE_POINTS;
        }
        if (!TensuraBridge.isLoaded()) {
            return null;
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.WARRIORS_AURA)
                && pair(AbilityCoreBridge.AURA)) {
            return AbilityCoreBridge.AURA;
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.WIZARDS_MAGICULES)
                && pair(AbilityCoreBridge.MAGICULE)) {
            return AbilityCoreBridge.MAGICULE;
        }
        return null;
    }

    /** Both halves of core's pairing rule for one resource (#88). */
    private static boolean pair(String resourceId) {
        return ResourceProviders.has(resourceId) && ResourceConsumers.has(resourceId);
    }

    /**
     * The routed charge: validate through the pair's provider, charge through
     * its consumer - core's validate-then-charge, so a short pool refuses the
     * verb with nothing consumed, exactly like the native paths' messages.
     * The pool pair keeps its MP/AP keys; the core wallets speak one
     * prettified line (foreign pairs included, forward-compatible).
     */
    private static Optional<Component> chargeRouted(ServerPlayer player, LivingEntity mob,
                                                    String resource, String curve, int reduction) {
        double amount = isPoolPair(resource)
                ? shapedEp(curve, TensuraBridge.readEp(mob).orElse(0.0D), reduction)
                : routedAmount(resource, shaped(curve, mob.getMaxHealth()), reduction,
                        PseudocoreConfig.captureCostXpPerMobHp());
        var provider = ResourceProviders.get(resource).orElse(null);
        var consumer = ResourceConsumers.get(resource).orElse(null);
        if (provider == null || consumer == null) {
            // pair() answered moments ago; a vanished pair refuses rather
            // than letting the verb run free (fail closed, defensive).
            return Optional.of(insufficient(resource, amount));
        }
        Affordability verdict = provider.check(PAYMENT_ID, player, amount);
        if (verdict == null || verdict.state() != Affordability.State.SUFFICIENT) {
            return Optional.of(insufficient(resource, amount));
        }
        // The exact snapshot a later refund hands back (core's #110 contract
        // takes the charged snapshot, never a recomputed amount) - charge and
        // refund run as one synchronous pair on this thread.
        LAST_CHARGED.set(verdict);
        consumer.charge(PAYMENT_ID, player, verdict);
        return Optional.empty();
    }

    /** The Tensura pair: its price is the EP basis, its refund the pools. */
    private static boolean isPoolPair(String resource) {
        return AbilityCoreBridge.AURA.equals(resource) || AbilityCoreBridge.MAGICULE.equals(resource);
    }

    /**
     * The routed amount for the core wallets over the shaped mob
     * scale (the wallet's curve applied by the caller - linear keeps it
     * the raw max health): health and hunger take the scale itself,
     * levels one per five points of it, and experience points the XP
     * backend's number - each after the same {@code core_efficiency}
     * reduction the native backends apply, so the enchantment switches
     * the wallet, never the price. Pure for fixtures.
     */
    static double routedAmount(String resource, double scale, int reductionLevel,
                               double xpPerMobHp) {
        if (BuiltinResources.EXPERIENCE_POINTS.equals(resource)) {
            return xpCost(scale, xpPerMobHp, reductionLevel);
        }
        double scaled = scale * (1.0D - reductionFor(reductionLevel));
        if (BuiltinResources.HEALTH.equals(resource) || BuiltinResources.HUNGER.equals(resource)) {
            return scaled;
        }
        if (BuiltinResources.EXPERIENCE_LEVELS.equals(resource)) {
            return Math.ceil(scaled / MOB_HP_PER_LEVEL);
        }
        throw new IllegalArgumentException("not a routed core wallet: " + resource);
    }

    /** The refusal line for a routed payment; the pool pair keeps its historic keys. */
    private static Component insufficient(String resource, double amount) {
        if (AbilityCoreBridge.AURA.equals(resource)) {
            return Component.translatable("pseudocore.message.insufficient_ap", Math.ceil(amount));
        }
        if (AbilityCoreBridge.MAGICULE.equals(resource)) {
            return Component.translatable("pseudocore.message.insufficient_mp", Math.ceil(amount));
        }
        if (BuiltinResources.EXPERIENCE_POINTS.equals(resource)) {
            return Component.translatable("pseudocore.message.insufficient_xp", Math.ceil(amount));
        }
        return Component.translatable("pseudocore.message.insufficient_resource",
                amountText(amount), resourceName(resource));
    }

    /** Whole numbers without a trailing .0 - the figure a pool needs to see. */
    private static String amountText(double amount) {
        return amount == Math.floor(amount) && !Double.isInfinite(amount)
                ? String.valueOf((long) amount) : String.valueOf(amount);
    }

    /** The wallet's display name: ours for core's ids, prettified for foreign ones. */
    static String resourceName(String resourceId) {
        if (BuiltinResources.HEALTH.equals(resourceId)) {
            return "Health";
        }
        if (BuiltinResources.HUNGER.equals(resourceId)) {
            return "Hunger";
        }
        if (BuiltinResources.EXPERIENCE_POINTS.equals(resourceId)) {
            return "Experience";
        }
        if (BuiltinResources.EXPERIENCE_LEVELS.equals(resourceId)) {
            return "Levels";
        }
        String path = resourceId.substring(resourceId.indexOf(':') + 1).replace('_', ' ');
        return Character.toUpperCase(path.charAt(0)) + path.substring(1);
    }

    /**
     * The wallet the next charge will draw from, as the tooltip's Payment
     * value (#186): the same branch structure as {@link #charge} - the
     * routed payment's wallet first, then the native answer (the pool
     * split, or experience points without Tensura) - so the description
     * can never name a resource the charge would not take. Delegates to
     * {@link #routedResource} for the routed half, so charge and tooltip
     * cannot drift apart.
     */
    static Component paymentValue(HolderLookup.Provider registries, ItemStack core) {
        String routed = routedResource(registries, core);
        if (routed != null) {
            if (AbilityCoreBridge.AURA.equals(routed)) {
                return Component.translatable("pseudocore.tooltip.payment.aura");
            }
            if (AbilityCoreBridge.MAGICULE.equals(routed)) {
                return Component.translatable("pseudocore.tooltip.payment.magicule");
            }
            if (BuiltinResources.HEALTH.equals(routed)) {
                return Component.translatable("pseudocore.tooltip.payment.health");
            }
            if (BuiltinResources.HUNGER.equals(routed)) {
                return Component.translatable("pseudocore.tooltip.payment.hunger");
            }
            if (BuiltinResources.EXPERIENCE_LEVELS.equals(routed)) {
                return Component.translatable("pseudocore.tooltip.payment.levels");
            }
            // Points: the last wallet, the only one routedResource can
            // still be holding at this point.
            return Component.translatable("pseudocore.tooltip.payment.xp");
        }
        if (!TensuraBridge.isLoaded()) {
            // The XP fallback is the native wallet without Tensura - the
            // enchantments cannot route what no pool pair can hold.
            return Component.translatable("pseudocore.tooltip.payment.xp");
        }
        // The native pool path: shares() decides, aura first (#165).
        if (ModEnchantments.has(registries, core, ModEnchantments.WARRIORS_AURA)) {
            return Component.translatable("pseudocore.tooltip.payment.aura");
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.WIZARDS_MAGICULES)) {
            return Component.translatable("pseudocore.tooltip.payment.magicule");
        }
        return Component.translatable("pseudocore.tooltip.payment.split");
    }

    /** XP points, never levels: total points checked, then deducted. */
    private static Optional<Component> chargeXp(ServerPlayer player, LivingEntity mob, int reduction) {
        long cost = xpCost(mob.getMaxHealth(), PseudocoreConfig.captureCostXpPerMobHp(), reduction);
        if (cost <= 0L) {
            return Optional.empty();
        }
        if (player.totalExperience < cost) {
            return Optional.of(Component.translatable("pseudocore.message.insufficient_xp", cost));
        }
        player.giveExperiencePoints(-(int) cost);
        return Optional.empty();
    }

    /**
     * EP as MP: half-half by default, wholly moved to one pool by the
     * payment enchantments (#165).
     */
    private static Optional<Component> chargeMp(ServerPlayer player, LivingEntity mob, ItemStack core,
                                                String curve, int reduction) {
        double cost = shapedEp(curve, TensuraBridge.readEp(mob).orElse(0.0D), reduction);
        if (cost <= 0.0D) {
            return Optional.empty();
        }
        var pools = TensuraBridge.readPools(player);
        if (pools.isEmpty()) {
            return Optional.empty(); // no storage holder here: no economy, playable
        }
        double aura = pools.get()[0];
        double magicule = pools.get()[1];
        Shares shares = shares(player.level().registryAccess(), core, cost);
        if (magicule < shares.mp()) {
            return Optional.of(Component.translatable("pseudocore.message.insufficient_mp",
                    Math.ceil(shares.mp())));
        }
        if (aura < shares.ap()) {
            return Optional.of(Component.translatable("pseudocore.message.insufficient_ap",
                    Math.ceil(shares.ap())));
        }
        TensuraBridge.writePools(player, aura - shares.ap(), magicule - shares.mp());
        return Optional.empty();
    }

    /** One cost's pool shares (#165): charge takes them, refund gives them back. */
    private record Shares(double mp, double ap) {
    }

    /**
     * How a cost splits across the pools for this core (#165):
     * {@code warriors_aura} takes it all to AP, {@code wizards_magicules}
     * all to MP, and without either the default splits it evenly - the
     * aura enchantment wins if both sit on one core. Charge and refund
     * both read it, so the two can never drift apart.
     */
    private static Shares shares(HolderLookup.Provider registries, ItemStack core, double cost) {
        boolean auraOnly = ModEnchantments.has(registries, core, ModEnchantments.WARRIORS_AURA);
        boolean magiculeOnly = !auraOnly
                && ModEnchantments.has(registries, core, ModEnchantments.WIZARDS_MAGICULES);
        double mp = auraOnly ? 0.0D : (magiculeOnly ? cost : cost / 2.0D);
        double ap = auraOnly ? cost : (magiculeOnly ? 0.0D : cost / 2.0D);
        return new Shares(mp, ap);
    }

    /**
     * Give back a charge taken for a capture that did not happen (#159's
     * dragon path, where IaF's own guard can still refuse after our gates
     * ran). Symmetric recomputation: the same stack, mob and enchantments
     * produce the same amounts, so no handle needs tracking.
     */
    public static void refund(ServerPlayer player, LivingEntity mob, ItemStack core) {
        var registries = player.level().registryAccess();
        int reduction = ModEnchantments.levelOf(registries, core, ModEnchantments.CORE_EFFICIENCY);
        String resource = routedResource(registries, core);
        String curve = curveFor(registries, core);
        if (resource != null) {
            refundRouted(player, mob, resource, curve, reduction);
            return;
        }
        if (!TensuraBridge.isLoaded()) {
            long cost = xpCost(mob.getMaxHealth(), PseudocoreConfig.captureCostXpPerMobHp(), reduction);
            if (cost > 0L) {
                player.giveExperiencePoints((int) cost);
            }
            return;
        }
        var pools = TensuraBridge.readPools(player);
        if (pools.isEmpty()) {
            return;
        }
        double cost = shapedEp(curve, TensuraBridge.readEp(mob).orElse(0.0D), reduction);
        Shares shares = shares(registries, core, cost);
        TensuraBridge.writePools(player, pools.get()[0] + shares.ap(), pools.get()[1] + shares.mp());
    }

    /**
     * Give back a routed charge: first through core's refund contract
     * (#110 - the exact charged snapshot, inverted by the pair's own
     * owner, which is the only correct answer for a foreign pair), and
     * only when core answers false (no consumer, not refundable, threw)
     * through the local mirrors - the pool pair writes the same Tensura
     * pools its consumer writes, the core wallets mirror core's
     * own arithmetic for a pre-refund-API core. The pre-charge provider
     * check guarantees no floor was hit, so the mirrors are exact.
     */
    private static void refundRouted(ServerPlayer player, LivingEntity mob, String resource,
                                     String curve, int reduction) {
        Affordability charged = LAST_CHARGED.get();
        LAST_CHARGED.remove();
        if (charged != null && resource.equals(charged.resourceId())
                && ResourceConsumers.refund(PAYMENT_ID, player, charged)) {
            return;
        }
        if (isPoolPair(resource)) {
            var pools = TensuraBridge.readPools(player);
            if (pools.isEmpty()) {
                return;
            }
            double amount = shapedEp(curve, TensuraBridge.readEp(mob).orElse(0.0D), reduction);
            if (AbilityCoreBridge.AURA.equals(resource)) {
                TensuraBridge.writePools(player, pools.get()[0] + amount, pools.get()[1]);
            } else {
                TensuraBridge.writePools(player, pools.get()[0], pools.get()[1] + amount);
            }
            return;
        }
        double amount = routedAmount(resource, shaped(curve, mob.getMaxHealth()), reduction,
                PseudocoreConfig.captureCostXpPerMobHp());
        if (BuiltinResources.HEALTH.equals(resource)) {
            player.setHealth((float) Math.min(player.getMaxHealth(), player.getHealth() + amount));
        } else if (BuiltinResources.HUNGER.equals(resource)) {
            var food = player.getFoodData();
            food.setFoodLevel(Math.min(20, food.getFoodLevel() + (int) Math.ceil(amount)));
        } else if (BuiltinResources.EXPERIENCE_POINTS.equals(resource)) {
            player.giveExperiencePoints((int) Math.ceil(amount));
        } else if (BuiltinResources.EXPERIENCE_LEVELS.equals(resource)) {
            player.giveExperienceLevels((int) Math.ceil(amount));
        }
    }
}
//?} else {
/*
package org.bitwisemadness.pseudocore.util;

import java.util.Optional;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.bitwisemadness.pseudocore.PseudocoreConstants;
import org.bitwisemadness.pseudocore.config.PseudocoreConfig;
import org.bitwisemadness.pseudocore.registry.ModEnchantments;

/^*
 * The capture economy (#159): one cost function for the three "mob goes
 * into a core" verbs - capture, recall and death-preserve - with two
 * backends.
 *
 * <p>With Tensura installed the cost is the mob's <b>EP</b>, split
 * evenly between <b>MP (magicule)</b> and <b>AP (aura)</b> by default
 * (#165), or moved wholly to one pool by the {@code warriors_aura} /
 * {@code wizards_magicules} enchantments. Without it the cost is vanilla
 * <b>XP points</b> at the mob's {@code max HP x captureCost.xpPerMobHp}.
 * {@code core_efficiency} discounts either backend (15% per level, six
 * levels = 90% off), so the reduction enchantment works on any server
 * while the pool pair stays Tensura-only. Release and the clear gesture
 * never call this class.</p>
 *
 * <p>The payment-switch family (the routed wallets through Ability Core's
 * provider/consumer pairs) rides the neoforge side: ability-core's fabric
 * build carries no API surface in its Phase 1, so the fabric charge is
 * always native - the EP pool split with Tensura, vanilla XP without.
 * The wallet curves still govern the native prices (the same
 * {@link ScalingCurves} shapes), so a pack's configured prices hold on
 * both loaders.</p>
 *
 * <p>Nothing here throws: an unreadable pool, a missing enchantment or a
 * mob without EP degrade to a zero cost rather than a refusal, because
 * "no economy in this environment" must stay playable.</p>
 ^/
public final class PseudocoreCosts {

    /^* Per level, so level VI = 90% off and a cast is never free. ^/
    public static final double REDUCTION_PER_LEVEL = CaptureCostMath.REDUCTION_PER_LEVEL;

    /^* The reduction enchantment's maximum level (#159's linear table). ^/
    public static final int MAX_REDUCTION_LEVELS = CaptureCostMath.MAX_REDUCTION_LEVELS;

    /^* The XP backend's default per-HP multiplier (#159), also the config default. ^/
    public static final int DEFAULT_XP_PER_MOB_HP = CaptureCostMath.DEFAULT_XP_PER_MOB_HP;

    /^* One payment level per five points of the mob's health (the levels route). ^/
    private static final double MOB_HP_PER_LEVEL = 5.0D;

    private PseudocoreCosts() {
    }

    /^* The pure math lives in {@link CaptureCostMath}, which junit pins directly. ^/
    public static double reductionFor(int level) {
        return CaptureCostMath.reductionFor(level);
    }

    /^* The MP/EP backend's final cost, after reduction. ^/
    public static double epCost(double mobEp, int reductionLevel) {
        return CaptureCostMath.epCost(mobEp, reductionLevel);
    }

    /^* The XP backend's cost in whole experience points (#159). ^/
    public static long xpCost(double mobMaxHealth, double xpPerMobHp, int reductionLevel) {
        return CaptureCostMath.xpCost(mobMaxHealth, xpPerMobHp, reductionLevel);
    }

    /^*
     * Charge one "mob goes in" verb (#159). Returns empty when the cost
     * was charged (or was zero), or the message to show the player when
     * their pool is short - in which case nothing is consumed and the
     * caller must refuse the verb.
     *
     * @param player who pays; also the enchantment carrier's owner
     * @param mob    the mob going in (EP or max HP basis)
     * @param core   the core being filled (its enchantments decide the
     *               reduction and the pool)
     ^/
    public static Optional<Component> charge(ServerPlayer player, LivingEntity mob, ItemStack core) {
        var registries = player.level().registryAccess();
        int reduction = ModEnchantments.levelOf(registries, core, ModEnchantments.CORE_EFFICIENCY);
        String curve = curveFor(registries, core);
        if (!TensuraBridge.isLoaded()) {
            // The XP fallback is the default wallet, not a payment
            // enchantment's - no curve governs it.
            return chargeXp(player, mob, reduction);
        }
        return chargeMp(player, mob, core, curve, reduction);
    }

    /^*
     * The governing payment enchantment's curve (same precedence as the
     * wallet choice), or linear when no payment enchantment rules the
     * core - so every default price keeps today's straight proportion.
     ^/
    private static String curveFor(HolderLookup.Provider registries, ItemStack core) {
        if (ModEnchantments.has(registries, core, ModEnchantments.PRANAS_BREATH)) {
            return PseudocoreConfig.paymentCurve("pranas_breath");
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.GOURMETS_HUNGER)) {
            return PseudocoreConfig.paymentCurve("gourmets_hunger");
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.EXPERIENCEDS_TEACHINGS)) {
            return PseudocoreConfig.paymentCurve("experienceds_teachings");
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.WARRIORS_AURA)) {
            return PseudocoreConfig.paymentCurve("warriors_aura");
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.WIZARDS_MAGICULES)) {
            return PseudocoreConfig.paymentCurve("wizards_magicules");
        }
        return ScalingCurves.LINEAR;
    }

    /^*
     * The wallet's shaped scale: its curve over the raw mob scale, at the
     * configured reference. An unknown curve name degrades to linear with
     * a warning - a config typo must never refuse a capture. Package
     * visibility so the fixtures pin the shapes.
     ^/
    static double shaped(String curveName, double rawScale) {
        var curve = ScalingCurves.get(curveName);
        if (curve.isEmpty()) {
            PseudocoreConstants.LOGGER.warn("Unknown payment curve '{}' - pricing linearly", curveName);
            curve = ScalingCurves.get(ScalingCurves.LINEAR);
        }
        return curve.orElseThrow().apply(rawScale, PseudocoreConfig.paymentCurveReference());
    }

    /^* The EP basis under the wallet's curve, then the reduction (linear = {@link #epCost}). ^/
    private static double shapedEp(String curve, double ep, int reduction) {
        return shaped(curve, ep) * (1.0D - reductionFor(reduction));
    }

    /^*
     * The wallet the next charge will draw from, as the tooltip's Payment
     * value (#186): the native answer - the pool split with Tensura, or
     * experience points without. The routed payment's wallet rides the
     * neoforge side (core's fabric API phase).
     ^/
    public static net.minecraft.network.chat.Component paymentValue(
            net.minecraft.core.HolderLookup.Provider registries, ItemStack core) {
        if (!TensuraBridge.isLoaded()) {
            return net.minecraft.network.chat.Component.translatable(
                    "pseudocore.tooltip.payment.xp");
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.WARRIORS_AURA)) {
            return net.minecraft.network.chat.Component.translatable(
                    "pseudocore.tooltip.payment.aura");
        }
        if (ModEnchantments.has(registries, core, ModEnchantments.WIZARDS_MAGICULES)) {
            return net.minecraft.network.chat.Component.translatable(
                    "pseudocore.tooltip.payment.magicule");
        }
        return net.minecraft.network.chat.Component.translatable(
                "pseudocore.tooltip.payment.split");
    }

    /^* XP points, never levels: total points checked, then deducted. ^/
    private static Optional<Component> chargeXp(ServerPlayer player, LivingEntity mob, int reduction) {
        long cost = xpCost(mob.getMaxHealth(), PseudocoreConfig.captureCostXpPerMobHp(), reduction);
        if (cost <= 0L) {
            return Optional.empty();
        }
        if (player.totalExperience < cost) {
            return Optional.of(Component.translatable("pseudocore.message.insufficient_xp", cost));
        }
        player.giveExperiencePoints(-(int) cost);
        return Optional.empty();
    }

    /^*
     * EP as MP: half-half by default, wholly moved to one pool by the
     * payment enchantments (#165).
     ^/
    private static Optional<Component> chargeMp(ServerPlayer player, LivingEntity mob, ItemStack core,
                                                String curve, int reduction) {
        double cost = shapedEp(curve, TensuraBridge.readEp(mob).orElse(0.0D), reduction);
        if (cost <= 0.0D) {
            return Optional.empty();
        }
        var pools = TensuraBridge.readPools(player);
        if (pools.isEmpty()) {
            return Optional.empty(); // no storage holder here: no economy, playable
        }
        double aura = pools.get()[0];
        double magicule = pools.get()[1];
        Shares shares = shares(player.level().registryAccess(), core, cost);
        if (magicule < shares.mp()) {
            return Optional.of(Component.translatable("pseudocore.message.insufficient_mp",
                    Math.ceil(shares.mp())));
        }
        if (aura < shares.ap()) {
            return Optional.of(Component.translatable("pseudocore.message.insufficient_ap",
                    Math.ceil(shares.ap())));
        }
        TensuraBridge.writePools(player, aura - shares.ap(), magicule - shares.mp());
        return Optional.empty();
    }

    /^* One cost's pool shares (#165): charge takes them, refund gives them back. ^/
    private record Shares(double mp, double ap) {
    }

    /^*
     * How a cost splits across the pools for this core (#165):
     * {@code warriors_aura} takes it all to AP, {@code wizards_magicules}
     * all to MP, and without either the default splits it evenly - the
     * aura enchantment wins if both sit on one core. Charge and refund
     * both read it, so the two can never drift apart.
     ^/
    private static Shares shares(HolderLookup.Provider registries, ItemStack core, double cost) {
        boolean auraOnly = ModEnchantments.has(registries, core, ModEnchantments.WARRIORS_AURA);
        boolean magiculeOnly = !auraOnly
                && ModEnchantments.has(registries, core, ModEnchantments.WIZARDS_MAGICULES);
        double mp = auraOnly ? 0.0D : (magiculeOnly ? cost : cost / 2.0D);
        double ap = auraOnly ? cost : (magiculeOnly ? 0.0D : cost / 2.0D);
        return new Shares(mp, ap);
    }

    /^*
     * Give back a charge taken for a capture that did not happen (#159's
     * dragon path, where IaF's own guard can still refuse after our gates
     * ran). Symmetric recomputation: the same stack, mob and enchantments
     * produce the same amounts, so no handle needs tracking.
     ^/
    public static void refund(ServerPlayer player, LivingEntity mob, ItemStack core) {
        var registries = player.level().registryAccess();
        int reduction = ModEnchantments.levelOf(registries, core, ModEnchantments.CORE_EFFICIENCY);
        String curve = curveFor(registries, core);
        if (!TensuraBridge.isLoaded()) {
            long cost = xpCost(mob.getMaxHealth(), PseudocoreConfig.captureCostXpPerMobHp(), reduction);
            if (cost > 0L) {
                player.giveExperiencePoints((int) cost);
            }
            return;
        }
        var pools = TensuraBridge.readPools(player);
        if (pools.isEmpty()) {
            return;
        }
        double cost = shapedEp(curve, TensuraBridge.readEp(mob).orElse(0.0D), reduction);
        Shares shares = shares(registries, core, cost);
        TensuraBridge.writePools(player, pools.get()[0] + shares.ap(), pools.get()[1] + shares.mp());
    }

}
*///?}

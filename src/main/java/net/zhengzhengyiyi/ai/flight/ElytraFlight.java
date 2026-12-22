package net.zhengzhengyiyi.ai.flight;

import carpet.patches.EntityPlayerMPFake;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.Vec3d;

/**
 * Shared elytra-flight helpers for bot maneuvers.
 *
 * Everything here steers the bot with vanilla physics only: yaw/pitch aim
 * plus the real movement inputs ({@code forwardSpeed} etc.) that
 * {@code travel()/calcGlidingVelocity} consume, or plain {@code setPosition}
 * steps for ground walking. No maneuver-specific state lives here.
 *
 * Also owns the real-flight tracker: peak Y of each airtime and the drop
 * completed at each touchdown. {@code fallDistance} alone is unreliable for
 * fake players (pearl teleports never go through {@code move()}), so drops
 * are measured from actual position changes every tick.
 */
public final class ElytraFlight {

    private static final int SLOT_CHESTPLATE = 0;

    /** Per-bot flight state - static fields would be shared (and corrupted)
     *  across every fake player in the world. WeakHashMap lets dead bots
     *  be garbage-collected instead of leaking entries. */
    private static final class FlightState {
        double peakY = Double.NaN;
        double landingDrop = 0.0;
        int ticksOnGround = 1_000_000;
        int lastTrackAge = -1;
    }

    private static final java.util.Map<EntityPlayerMPFake, FlightState> STATES =
            new java.util.WeakHashMap<>();

    private static FlightState state(EntityPlayerMPFake bot) {
        return STATES.computeIfAbsent(bot, b -> new FlightState());
    }

    private ElytraFlight() {
    }

    // ------------------------------------------------------------------
    // Flight tracking
    // ------------------------------------------------------------------

    /**
     * Call every tick. Records the apex of each airtime and the real drop
     * on touchdown, so combat code can tell "landed from a dive" apart from
     * "been standing on the floor".
     */
    public static void track(EntityPlayerMPFake bot) {
        FlightState s = state(bot);
        // moveTowards calls this up to 3x per tick via dampHorizontalVelocity -
        // only count once per entity tick or every counter runs ~3x fast
        if (s.lastTrackAge == bot.age) {
            return;
        }
        s.lastTrackAge = bot.age;
        if (bot.isOnGround()) {
            if (!Double.isNaN(s.peakY)) {
                // Just transitioned airborne -> ground: the drop is real
                s.landingDrop = Math.max(0.0, s.peakY - bot.getY());
            }
            // Clear fallDistance while grounded. Fake-player movement via
            // setPosition/teleports doesn't always run the landing reset,
            // and the jump-crit hop can relaunch before it clears - a
            // stale value then "saves" the fall into the next attack.
            bot.fallDistance = 0f;
            s.ticksOnGround++;
            s.peakY = Double.NaN;
            // Expire the landing drop once the post-landing window passes -
            // otherwise a stale big drop keeps authorizing mace on the ground
            if (s.ticksOnGround > 8) {
                s.landingDrop = 0.0;
            }
        } else {
            s.ticksOnGround = 0;
            // New airtime: the previous landing's drop no longer applies -
            // this flight's own velocity/fallDistance will be measured.
            s.landingDrop = 0.0;
            s.peakY = Double.isNaN(s.peakY)
                    ? bot.getY() : Math.max(s.peakY, bot.getY());
        }
    }

    /** Blocks dropped in the most recently completed landing. */
    public static double landingDrop(EntityPlayerMPFake bot) {
        return state(bot).landingDrop;
    }

    /** Ticks since the bot last left the ground (large while grounded). */
    public static int ticksOnGround(EntityPlayerMPFake bot) {
        return state(bot).ticksOnGround;
    }

    /**
     * Live drop for the CURRENT state: while airborne it's apex-minus-Y
     * (how far it has fallen so far this flight); on the ground it's the
     * last completed landing drop (0 once the post-landing window expires).
     * Unlike {@code fallDistance} this is measured from real positions,
     * so pearl teleports can't fake it.
     */
    public static double currentDrop(EntityPlayerMPFake bot) {
        FlightState s = state(bot);
        if (bot.isOnGround()) {
            return s.landingDrop;
        }
        return Double.isNaN(s.peakY) ? 0.0 : Math.max(0.0, s.peakY - bot.getY());
    }

    // ------------------------------------------------------------------
    // Aim
    // ------------------------------------------------------------------

    public static void look(EntityPlayerMPFake bot, float yaw, float pitch) {
        bot.setYaw(yaw);
        bot.setPitch(pitch);
        // Vanilla glide physics flies along yaw/pitch, but the rendered
        // head/body follow headYaw/bodyYaw - sync them or the bot appears
        // to fly somewhere its head isn't pointing.
        bot.setHeadYaw(yaw);
        bot.setBodyYaw(yaw);
    }

    public static void aim(EntityPlayerMPFake bot, double x, double y, double z) {
        look(bot, yawTo(bot, x, z), pitchTo(bot, x, y, z));
    }

    public static void aimAtChest(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        aim(bot, target.getX(), target.getY() + 1.2, target.getZ());
    }

    public static float yawTo(EntityPlayerMPFake bot, double x, double z) {
        return (float) Math.toDegrees(Math.atan2(z - bot.getZ(), x - bot.getX())) - 90.0f;
    }

    public static float pitchTo(EntityPlayerMPFake bot, double x, double y, double z) {
        double dx = x - bot.getX();
        double dy = y - bot.getY();
        double dz = z - bot.getZ();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        return (float) Math.toDegrees(Math.atan2(-dy, horizontal));
    }

    // ------------------------------------------------------------------
    // Intercept prediction
    // ------------------------------------------------------------------

    /**
     * Predicted intercept point: target position + velocity *
     * time-to-intercept, solved from the real closing speed, with one
     * refinement pass so fast-strafing targets don't make the bot lag.
     * Y is raised to chest height.
     */
    public static Vec3d intercept(EntityPlayerMPFake bot, ServerPlayerEntity target,
            double closingSpeed, double maxLead) {
        Vec3d tv = target.getVelocity();
        double hd = horizDist(bot, target);
        double lead = Math.min(hd / closingSpeed, maxLead);
        double ix = target.getX() + tv.x * lead - bot.getX();
        double iz = target.getZ() + tv.z * lead - bot.getZ();
        lead = Math.min(Math.sqrt(ix * ix + iz * iz) / closingSpeed, maxLead);
        return new Vec3d(
                target.getX() + tv.x * lead,
                target.getY() + 1.0 + tv.y * lead,
                target.getZ() + tv.z * lead);
    }

    // ------------------------------------------------------------------
    // Movement primitives
    // ------------------------------------------------------------------

    /** The vanilla glide drive inputs - without these the elytra goes nowhere. */
    public static void glideInput(EntityPlayerMPFake bot) {
        bot.forwardSpeed = 1.0f;
        bot.sidewaysSpeed = 0f;
        bot.upwardSpeed = 0f;
    }

    // ------------------------------------------------------------------
    // Debug
    // ------------------------------------------------------------------

    private static int glideDebugTick = 0;

    /**
     * Debug: dumps the full glide state every 10 ticks so we can see why
     * a bot that is looking somewhere isn't translating. Call once per
     * tick from each flight path; it self-throttles.
     */
    public static void debugGlide(EntityPlayerMPFake bot, String where) {
        if (++glideDebugTick % 10 != 0) {
            return;
        }
        Vec3d v = bot.getVelocity();
        System.out.println(String.format(
                "[glide-debug] %-8s pos=%.2f,%.2f,%.2f yaw=%.1f pitch=%.1f headYaw=%.1f "
                        + "vel=%.3f,%.3f,%.3f fwd=%.2f side=%.2f up=%.2f "
                        + "gliding=%s ground=%s chest=%s",
                where, bot.getX(), bot.getY(), bot.getZ(),
                bot.getYaw(), bot.getPitch(), bot.getHeadYaw(),
                v.x, v.y, v.z,
                bot.forwardSpeed, bot.sidewaysSpeed, bot.upwardSpeed,
                bot.isGliding(), bot.isOnGround(),
                bot.getEquippedStack(EquipmentSlot.CHEST).getItem()));
    }

    /**
     * Starts gliding and seeds horizontal momentum toward (tx, tz).
     * Vanilla {@code calcGlidingVelocity} only steers/scales the horizontal
     * speed the entity ALREADY has - it cannot create any. A bot that
     * deploys with ~0 horizontal velocity just plummets straight down,
     * which is exactly what the glide-debug logs showed (vel.x/z = 0).
     * Real players always jump forward when deploying, so they carry
     * momentum in; this does the same.
     */
    public static void deployGlide(EntityPlayerMPFake bot, double tx, double tz) {
        Vec3d v = bot.getVelocity();
        double cur = Math.sqrt(v.x * v.x + v.z * v.z);
        if (cur >= 0.3) {
            return; // already has momentum (jump, dive, pearl landing)
        }
        double dx = tx - bot.getX();
        double dz = tz - bot.getZ();
        double hd = Math.sqrt(dx * dx + dz * dz);
        if (hd < 0.05) {
            return;
        }
        // ~0.4 b/t - roughly the horizontal speed of a player jumping forward
        bot.setVelocity(dx / hd * 0.4, v.y, dz / hd * 0.4);
    }

    /** One 0.26 b/t step toward (tx, tz), the same model the built-in AI uses. */
    public static void walkStep(EntityPlayerMPFake bot, double tx, double tz) {
        double dx = tx - bot.getX();
        double dz = tz - bot.getZ();
        double hd = Math.sqrt(dx * dx + dz * dz);
        if (hd <= 0.3) {
            return;
        }
        double step = Math.min(0.26, hd);
        bot.setPosition(new Vec3d(
                bot.getX() + dx / hd * step, bot.getY(), bot.getZ() + dz / hd * step));
    }

    /**
     * Keeps the bot closing on the target during a wait phase: walks on
     * the ground (same setPosition model as the built-in movement),
     * elytra-glides when airborne.
     */
    public static void approach(EntityPlayerMPFake bot, ServerPlayerEntity target, double closingSpeed) {
        if (target == null || !target.isAlive()) {
            return;
        }
        double hd = horizDist(bot, target);
        // Personal space: never close inside ~1.4 blocks on foot - any
        // closer and the hitboxes overlap, so vanilla entity collision
        // shoves the target (the "bot pushes the player" bug)
        if (hd < 1.4) {
            return;
        }
        Vec3d aim = intercept(bot, target, closingSpeed, 15.0);

        if (bot.isOnGround()) {
            if (!bot.isGliding()) {
                look(bot, yawTo(bot, aim.x, aim.z), pitchTo(bot, aim.x, aim.y, aim.z));
                walkStep(bot, aim.x, aim.z);
            }
            return;
        }
        // Airborne: real elytra flight, slight dive bias for speed
        ensureElytra(bot);
        if (!bot.isGliding()) {
            bot.startGliding();
            deployGlide(bot, aim.x, aim.z);
        }
        glideInput(bot);
        // +6° dive bias for speed, clamped so steep closes can't pitch
        // the elytra into a vertical plummet
        look(bot, yawTo(bot, aim.x, aim.z),
                Math.min(pitchTo(bot, aim.x, aim.y, aim.z) + 6f, 55f));
        // debugGlide(bot, "approach"); // mace-only glide logging disabled
    }

    // ------------------------------------------------------------------
    // Elytra <-> chestplate equipment swaps
    // ------------------------------------------------------------------

    public static void ensureElytra(EntityPlayerMPFake bot) {
        ItemStack chest = bot.getEquippedStack(EquipmentSlot.CHEST);
        if (chest.getItem() == Items.ELYTRA) {
            return;
        }
        // Put the chestplate back in its hotbar slot before re-equipping elytra
        if (chest.getItem() == Items.NETHERITE_CHESTPLATE) {
            bot.getInventory().setStack(SLOT_CHESTPLATE, chest.copy());
        }
        bot.equipStack(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
    }

    /**
     * Swaps the elytra for the netherite chestplate so the bot drops instead
     * of gliding - required for mace smash hits.
     */
    public static void equipChestplate(EntityPlayerMPFake bot) {
        ItemStack chest = bot.getEquippedStack(EquipmentSlot.CHEST);
        if (chest.getItem() == Items.NETHERITE_CHESTPLATE) {
            return;
        }
        ItemStack chestplate = bot.getInventory().getStack(SLOT_CHESTPLATE);
        if (chestplate.getItem() == Items.NETHERITE_CHESTPLATE) {
            bot.equipStack(EquipmentSlot.CHEST, chestplate.copy());
            bot.getInventory().setStack(SLOT_CHESTPLATE, ItemStack.EMPTY);
        }
    }

    // ------------------------------------------------------------------
    // Distance
    // ------------------------------------------------------------------

    public static double distance(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        return distance(bot, target.getX(), target.getY(), target.getZ());
    }

    public static double distance(EntityPlayerMPFake bot, double x, double y, double z) {
        return dist(bot.getX(), bot.getY(), bot.getZ(), x, y, z);
    }

    public static double dist(double x1, double y1, double z1, double x2, double y2, double z2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double dz = z2 - z1;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public static double horizDist(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        return horizDist(bot, target.getX(), target.getZ());
    }

    public static double horizDist(EntityPlayerMPFake bot, double x, double z) {
        double dx = x - bot.getX();
        double dz = z - bot.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }
}

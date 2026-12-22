package net.zhengzhengyiyi.ai.modes.mace;

import static net.zhengzhengyiyi.ai.flight.ElytraFlight.*;

import carpet.patches.EntityPlayerMPFake;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.PlayerInput;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;

/**
 * Tick-based maneuvers for the mace bot.
 *
 * Each maneuver is a sequence of ticks pushed onto {@link MaceScript#ACTIONS}.
 * Fixed waits are pushed as hold-ticks; dynamic waits (pearl landing, enemy
 * teleport) re-push themselves each tick until their condition is met, so a
 * task only continues once the previous one has actually finished.
 *
 * Movement/aim/flight helpers live in {@link net.zhengzhengyiyi.ai.flight.ElytraFlight}.
 *
 * Hotbar layout (see {@link MaceArmorSetup}):
 *   0 = chestplate, 1 = mace, 2 = netherite sword, 3 = netherite axe,
 *   4 = ender pearls, 5 = wind charges
 */
public final class MaceManeuver {

    private static final int SLOT_MACE = 1;
    private static final int SLOT_SWORD = 2;
    private static final int SLOT_AXE = 3;
    private static final int SLOT_PEARL = 4;
    private static final int SLOT_WIND = 5;

    private static final int PEARL_COOLDOWN = 20; // ticks
    private static final int WIND_COOLDOWN = 10;  // ticks
    private static final int MAX_GLIDE_TICKS = 200;

    // Shared across bots; fine while only one mace bot is expected.
    private static final Cooldown PEARL = new Cooldown(PEARL_COOLDOWN);
    private static final Cooldown WIND = new Cooldown(WIND_COOLDOWN);

    // Entity id of the enemy pearl already chased - prevents re-chasing the
    // same pearl every cooldown cycle (each chase throws a mirror pearl, so
    // repeats make the bot teleport-bounce around the floor)
    private static int lastChasedPearlId = -1;

    // Pending stun slam: the bot.age at which the mace follow-up may fire,
    // set when an axe hit disables the enemy shield. The mace goes out
    // exactly 1 tick later, ignoring the attack cooldown. Per-bot: a
    // shared value would let one bot's axe hit fire another bot's mace.
    private static final Map<EntityPlayerMPFake, Integer> STUN_SLAM_AGE = new WeakHashMap<>();

    private MaceManeuver() {
    }

    /**
     * Every-tick emergency check, called from movement BEFORE the script
     * tick runs: pearl escapes are time-critical, so the moment an enemy
     * pearl is airborne the current maneuver is aborted and the chase
     * starts immediately instead of waiting for the script to go idle.
     */
    public static boolean tryEmergencyChase(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        // Pearl chase disabled: the bot no longer aborts its current
        // maneuver (climb, glide, pearl flight) when an enemy pearl
        // appears - it finishes what it's doing first.
        return false;
        /*
        if (bot == null || target == null || !target.isAlive() || !pearlReady(bot)) {
            return false;
        }
        Entity enemyPearl = findEnemyPearl(bot);
        if (enemyPearl == null || enemyPearl.getId() == lastChasedPearlId) {
            return false;
        }
        lastChasedPearlId = enemyPearl.getId();
        MaceScript.clear(bot);
        startPearlChase(bot, target, enemyPearl);
        return true;
        */
    }

    /**
     * Called every server tick while the action array is empty. Picks a
     * maneuver and pushes its first ticks; does nothing when the bot should
     * just keep using the built-in AI (e.g. already in melee range).
     */
    public static void plan(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        if (bot == null || target == null || !target.isAlive()) {
            return;
        }

        double horizontal = horizDist(bot, target);
        double dy = target.getY() - bot.getY();
        boolean hasWind = windReady(bot);
        boolean targetLow = target.getHealth() <= 10.0f || target.isGliding();

        // Pearl chase disabled - the bot ignores enemy pearls entirely and
        // continues its own maneuver plan
        /*
        Entity enemyPearl = findEnemyPearl(bot);
        if (enemyPearl != null && enemyPearl.getId() != lastChasedPearlId && pearlReady(bot)) {
            lastChasedPearlId = enemyPearl.getId();
            startPearlChase(bot, target, enemyPearl);
            return;
        }
        */

        // Standing on high ground with the target out of melee reach:
        // deploy the elytra and dive in for the mace smash. Doesn't
        // need pearls - the payoff is the mace, so this runs even while
        // pearls are on cooldown.
        if (bot.isOnGround() && !bot.isGliding()
                && bot.getY() - target.getY() >= 4.0 && horizontal > 4.5) {
            pursuit(bot, target, true);
            return;
        }

        // Point-blank on the ground with a wind charge ready: hurl it at
        // the bot's own feet to self-launch upward, then re-plan from the
        // air (apex catch / dive / whatever fits the new height).
        if (bot.isOnGround() && horizontal <= 5.0 && windReady(bot)) {
            startGroundBurst(bot);
            return;
        }

        if (!pearlReady(bot)) {
            // Pearl on cooldown: sword breach swap attacks up close, then the
            // pearl catch fires as soon as the cooldown finishes. At range,
            // weave closer instead of walking a straight line. Up close we
            // ALWAYS fight - never idle waiting for the pearl.
            if (horizontal <= 5.0) {
                startSwordRush(bot, target);
            } else {
                startStrafeApproach(bot, target);
            }
            return;
        }

        // Enemy committing to a mace approach - gliding on elytra or in a
        // fast airborne dive toward us. Pearl directly onto their path and
        // punish with swings while they're committed to the attack.
        boolean targetDiving = target.isGliding()
                || (!target.isOnGround() && target.getVelocity().y < -0.35);
        if (targetDiving) {
            startDirectHit(bot, target);
            return;
        }

        // Target turtling behind a shield in melee range: stun slam - axe
        // hit disables the shield, then mace/sword follow-up while it's down
        if (target.isBlocking() && horizontal <= 4.5
                && findSlot(bot, Items.NETHERITE_AXE) >= 0) {
            startShieldBreak(bot, target);
            return;
        }

        // Airborne and still rising right on top of the target - e.g.
        // just launched by a mace Wind Burst smash or a close-range
        // knockback. Don't pearl immediately: wait for the highest
        // point, then vertical pearl catch from the apex for maximum
        // height. Only within 2 blocks XZ and with pearl + wind charge.
        if (!bot.isOnGround() && bot.getVelocity().y > 0.15 && hasWind
                && horizontal <= 2.0) {
            startApexCatch(bot, target);
            return;
        }

        // Less than 8 blocks: instant pearl catch - minimal delay so the
        // boost connects fast (or a straight pearl if no wind charges)
        if (horizontal < 8.0) {
            if (hasWind) {
                startVerticalReset(bot, target, 1);
            } else {
                startDirectHit(bot, target);
            }
            return;
        }

        // Target is more than 3 blocks above and close enough that walking
        // can't reach: vertical pearl catch to generate the height needed
        // for a real smash, then glide in
        if (dy > 3.0 && horizontal <= 15.0 && bot.isOnGround() && hasWind) {
            startVerticalReset(bot, target, 5);
            return;
        }

        // Target low / airborne: pearl into player + burst hit
        if (targetLow) {
            startDirectHit(bot, target);
            return;
        }

        // Outside instant-catch range: wind-charge boost -> elytra climb ->
        // vertical pearl catch at the apex -> glide attack. Needs two
        // wind charges (one for the boost, one for the catch) and pearls.
        if (hasWind && windCount(bot) >= 2) {
            startWindBoostCatch(bot, target);
        } else {
            startDirectHit(bot, target);
        }
    }

    // ------------------------------------------------------------------
    // Wind-charge boost climb + apex pearl catch
    // ------------------------------------------------------------------

    /**
     * Tick 0: hurl a wind charge straight down - the self-boost launches the
     * bot upward. Then every tick equips elytra + forces gliding until the
     * bot reaches its apex (upward velocity exhausted), where the vertical
     * pearl catch is thrown as high as possible, followed by the usual
     * pursuit glide + mace smash.
     */
    private static void startWindBoostCatch(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        push(bot, act(() -> {
            if (bot.isGliding()) {
                bot.stopGliding();
            }
            // Straight down: pitch +88 deg, yaw is irrelevant for the boost
            look(bot, bot.getYaw(), 88f);
            throwItem(bot, SLOT_WIND);
            WIND.mark(bot);
        }));
        int[] ticks = {0};
        double[] baseY = {bot.getY()};
        loop(bot, () -> windClimbTick(bot, target, ticks, baseY));
    }

    /**
     * One tick of the post-boost climb. Returns false once the apex (or an
     * overhead position) is reached and the next maneuver has been queued.
     */
    private static boolean windClimbTick(EntityPlayerMPFake bot, ServerPlayerEntity target, int[] ticks, double[] baseY) {
        ticks[0]++;
        // Elytra + gliding flag every tick so the climb converts into a
        // real glide at the top instead of a flat fall
        ensureElytra(bot);
        if (!bot.isGliding()) {
            bot.startGliding();
            deployGlide(bot, target.getX(), target.getZ());
            if (ticks[0] == 1) {
                bot.jump(); // space press for the deploy animation
            }
        }
        // Vanilla glide drive: calcGlidingVelocity scales the look
        // direction by the movement input vector's horizontal length,
        // so forwardSpeed = 1 is what actually makes the bot move
        glideInput(bot);
        double vy = bot.getVelocity().y;
        boolean gainedHeight = bot.getY() > baseY[0] + 3.0;
        double hd = horizDist(bot, target);

        // Already overhead with enough height for a smash: skip the
        // apex catch and just fly into the player
        boolean overhead = bot.getY() > target.getY() + 5.0 && hd < 7.0;

        if (overhead || (vy <= 0.4 && ticks[0] > 4 && gainedHeight)
                || ticks[0] > 70 || !target.isAlive()) {
            // Highest point reached. If the pearl catch is still
            // possible (pearl + wind charge ready), do the vertical
            // catch up here; otherwise just glide into the player
            // and take the mace smash.
            if (!overhead && target.isAlive() && pearlReady(bot) && windReady(bot)) {
                // Bot is gliding fast here - a long charge delay lets it
                // drift far from the pearl's arc, so catch quickly (1 tick)
                startVerticalReset(bot, target, 1);
            } else {
                pursuit(bot, target);
            }
            return false;
        }
        // Steer with vanilla elytra physics only: aim at the target's
        // intercept point using time-to-intercept from closing speed
        Vec3d aim = intercept(bot, target, 1.5, 15.0);
        // While still rising keep the climb pitch; once the boost
        // momentum fades (or the bot is above the target) aim straight
        // at the intercept so it dives onto the player instead of
        // climbing past them
        float climbPitch = pitchTo(bot, aim.x, aim.y, aim.z);
        look(bot, yawTo(bot, aim.x, aim.z),
                vy > 0.4 ? Math.min(climbPitch, -8f) : Math.min(climbPitch - 6f, 55f));
        // debugGlide(bot, "climb"); // mace-only glide logging disabled
        return true;
    }

    /**
     * Point-blank wind burst: charge thrown straight down at the bot's
     * feet, self-launching it upward. Single tick - the next plan() sees
     * the bot airborne and rising and picks the follow-up.
     */
    private static void startGroundBurst(EntityPlayerMPFake bot) {
        push(bot, act(() -> {
            if (bot.isGliding()) {
                bot.stopGliding();
            }
            look(bot, bot.getYaw(), 88f);
            throwItem(bot, SLOT_WIND);
            WIND.mark(bot);
        }));
    }

    // ------------------------------------------------------------------
    // Apex pearl catch (post-launch)
    // ------------------------------------------------------------------

    /**
     * Waits for the bot's highest point after an upward launch (mace Wind
     * Burst, big knockback), then fires the vertical pearl catch from the
     * apex - same idea as the wind-climb apex catch, but for launches the
     * bot didn't ask for. If it lands or gains no real height first, the
     * loop just ends and plan() picks the next maneuver.
     */
    private static void startApexCatch(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        int[] ticks = {0};
        double[] baseY = {bot.getY()};
        loop(bot, () -> apexCatchTick(bot, target, ticks, baseY));
    }

    private static boolean apexCatchTick(EntityPlayerMPFake bot, ServerPlayerEntity target,
            int[] ticks, double[] baseY) {
        ticks[0]++;
        double vy = bot.getVelocity().y;
        boolean apex = bot.isOnGround() || vy <= 0.2 || ticks[0] > 80 || !target.isAlive();
        if (!apex) {
            return true; // still rising - keep waiting for the top
        }
        // At the highest point: only catch if the launch actually gained
        // height and both items are still ready, otherwise re-plan
        if (!bot.isOnGround() && bot.getY() > baseY[0] + 2.0
                && pearlReady(bot) && windReady(bot) && target.isAlive()) {
            startVerticalReset(bot, target, 5);
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Vertical pearl catch (high-altitude reset)
    // ------------------------------------------------------------------

    private static void startVerticalReset(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        startVerticalReset(bot, target, 5);
    }

    private static void startVerticalReset(EntityPlayerMPFake bot, ServerPlayerEntity target, int chargeDelay) {
        float yaw = yawTo(bot, target.getX(), target.getZ());
        // Straight up: the catch is about altitude, not distance - the
        // wind charge aims itself at the pearl's real arc below
        final float pitch = -90f;

        // Tick 0: jump + aim only. The pearl gets its own tick below -
        // throwing on the same tick as jump() could silently fail.
        push(bot, act(() -> {
            if (bot.isGliding()) {
                bot.stopGliding();
            }
            bot.jump();
            look(bot, yaw, pitch);
        }));

        // Tick 1: pearl nearly straight up toward the target
        push(bot, act(() -> {
            look(bot, yaw, pitch);
            throwItem(bot, SLOT_PEARL);
            PEARL.mark(bot);
        }));

        // Pearl flight time before the wind charge connects. A few ticks of
        // delay lets the pearl climb higher in its arc first, so the boost
        // intercepts it at a higher point -> more smash height
        for (int i = 0; i < chargeDelay; i++) {
            push(bot, act(() -> look(bot, yaw, pitch)));
        }

        // Wind charge from below - aims itself at the pearl's simulated
        // arc so the boost actually connects (a fixed pitch line misses
        // whenever the bot drifted during the delay)
        push(bot, act(() -> {
            aimChargeAtPearl(bot);
            throwItem(bot, SLOT_WIND);
            WIND.mark(bot);
        }));

        waitUntil(bot, target, 80, 1.8, () -> ownPearlLanded(bot), () -> pursuit(bot, target));
    }

    // ------------------------------------------------------------------
    // Pearl into player + attribute-swap hit
    // ------------------------------------------------------------------

    private static void startDirectHit(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        // Aim at the target's predicted position, not where they are
        // now: intercept() leads by target velocity * pearl flight time,
        // so a diving/falling/strafing target is caught on their route
        // instead of behind them. Pearl speed ~1.5 b/t sets the lead.
        Vec3d aim = intercept(bot, target, 1.5, 30.0);
        float yaw = yawTo(bot, aim.x, aim.z);
        // -4f keeps the slight upward arc compensation for pearl drop
        float pitch = pitchTo(bot, aim.x, aim.y, aim.z) - 4f;

        push(bot, act(() -> {
            look(bot, yaw, pitch);
            throwItem(bot, SLOT_PEARL);
            PEARL.mark(bot);
        }));

        // Wait until the pearl is about to land on/near the target
        waitUntil(bot, target, 60, 2.0, () -> pearlNearTarget(bot, target), () -> {
            // T-1: unequip elytra (swap to chestplate) and select the
            // weapon. The every-tick weapon gate downgrades it to sword
            // if the bot isn't actually falling >4 blocks.
            push(bot, act(() -> {
                equipChestplate(bot);
                select(bot, SLOT_MACE);
            }));
            // Landed: swing until the target dies, leaves range, or the
            // swing/tick budget runs out - each repush waits out the attack
            // cooldown so every hit is fully charged
            int[] swings = {0};
            int[] ticks = {0};
            loop(bot, () -> swingTick(bot, target, swings, ticks));
        });
    }

    /**
     * Stun slam vs a shield: axe hits disable the enemy shield, then the
     * bot follows up with {@link #smashHit} (mace on a real fall, sword on
     * the ground) while the shield is down. Ends when the target drops the
     * shield, leaves range, or the budget runs out.
     */
    private static void startShieldBreak(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        int[] ticks = {0};
        boolean[] shieldDown = {false};
        loop(bot, () -> shieldBreakTick(bot, target, ticks, shieldDown));
    }

    private static boolean shieldBreakTick(EntityPlayerMPFake bot, ServerPlayerEntity target, int[] ticks, boolean[] shieldDown) {
        ticks[0]++;
        if (!target.isAlive() || ticks[0] > 80 || distance(bot, target) > 4.5) {
            return false; // back to normal plan
        }
        aimAtChest(bot, target);
        if (!shieldDown[0] && target.isBlocking()) {
            // Axe disables the shield on a landed hit; smashHit queues the
            // 1-tick mace follow-up itself (stunSlamAge)
            select(bot, SLOT_AXE);
            if (bot.getAttackCooldownProgress(0.5f) >= 0.85f) {
                bot.attack(target);
                shieldDown[0] = true; // punish window starts now
                STUN_SLAM_AGE.put(bot, bot.age + 1); // mace follow-up in 1 tick
            }
        } else {
            // Shield disabled or dropped - punish with the weapon swap
            smashHit(bot, target);
        }
        return true;
    }

    /**
     * One tick of the melee swing chain. {@link #smashHit} picks
     * mace-vs-sword per hit and returns false while the attack cooldown is
     * still charging, so swings stay spaced.
     */
    private static boolean swingTick(EntityPlayerMPFake bot, ServerPlayerEntity target, int[] swings, int[] ticks) {
        ticks[0]++;
        // Cancel the chain when the bot lands from a real dive (>3 blocks
        // of actual drop) - the attack is done, hand back to plan() so the
        // next pearl catch / maneuver is prepared fresh. Small hop landings
        // (~1.25) don't trigger this, so jump-crit rhythm continues.
        if (!target.isAlive() || swings[0] >= 8 || ticks[0] > 60 || distance(bot, target) > 4.0
                || (bot.isOnGround() && landingDrop(bot) > 3.0)) {
            return false;
        }
        aimAtChest(bot, target);
        // Jump-crit rhythm: hop on the ground and only swing while
        // falling - vanilla crits need fallDistance > 0 and airborne.
        // Rising ticks just wait, so every landed hit is a crit.
        if (bot.isOnGround()) {
            bot.jump();
            return true;
        }
        if (bot.getVelocity().y <= 0.0 && smashHit(bot, target)) {
            swings[0]++;
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Pearl chase (punish enemy pearl escape)
    // ------------------------------------------------------------------

    private static void startPearlChase(EntityPlayerMPFake bot, ServerPlayerEntity target, Entity enemyPearl) {
        // Project the enemy pearl's landing point from position + velocity
        Vec3d pos = enemyPearl.getEntityPos();
        Vec3d vel = enemyPearl.getVelocity();
        double lead = Math.min(Math.max(distance(bot, pos.x, pos.y, pos.z) / 1.5, 4.0), 20.0);
        double px = pos.x + vel.x * lead;
        double py = pos.y + vel.y * lead;
        double pz = pos.z + vel.z * lead;

        // Pull the aim point down to the ground under the predicted spot
        World world = bot.getEntityWorld();
        Vec3d from = new Vec3d(px, py + 2.0, pz);
        Vec3d to = new Vec3d(px, py - 60.0, pz);
        var hit = world.raycast(new RaycastContext(
            from, to, RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE, bot));
        double groundY = hit.getType() == HitResult.Type.MISS ? py : hit.getPos().y + 0.5;

        float yaw = yawTo(bot, px, pz);
        float pitch = pitchTo(bot, px, groundY + 0.5, pz) - 4f; // arrive at/slightly behind their path

        // Tick 0: mirror pearl at their projected landing spot
        push(bot, act(() -> {
            look(bot, yaw, pitch);
            throwItem(bot, SLOT_PEARL);
            PEARL.mark(bot);
        }));

        // Tick 2: optional wind-charge boost along the same line while their pearl is airborne
        push(bot, act(() -> {
            Entity p = findEnemyPearl(bot);
            if (p != null && findSlot(bot, Items.WIND_CHARGE) >= 0) {
                aim(bot, p.getX(), p.getY() + 0.5, p.getZ());
                throwItem(bot, SLOT_WIND);
                WIND.mark(bot);
            }
        }));

        // Wait for the enemy pearl to land (they teleport), then punish
        waitUntil(bot, target, 80, 2.0, () -> findEnemyPearl(bot) == null, () -> {
            if (target.isAlive() && pearlReady(bot) && windReady(bot)
                    && distance(bot, target) <= 40.0) {
                startVerticalReset(bot, target);
                return;
            }
            // Lock on and swing while they are on pearl cooldown / can't escape
            int[] swings = {0};
            int[] ticks = {0};
            loop(bot, () -> swingTick(bot, target, swings, ticks));
        });
    }

    // ------------------------------------------------------------------
    // Pursuit: elytra glide -> chestplate swap -> dive -> mace smash
    // ------------------------------------------------------------------

    private static final class PursuitState {
        int budget = MAX_GLIDE_TICKS;
        int attacks = 0;
        int deployTicks = 0;
        boolean dropped = false;
        boolean dive = false;    // started on the ground: hop-deploy the elytra
        boolean launched = false; // the hop already fired
        double peakY = Double.NaN; // glide apex, for measuring the real drop
    }

    private static void pursuit(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        pursuit(bot, target, false);
    }

    private static void pursuit(EntityPlayerMPFake bot, ServerPlayerEntity target, boolean dive) {
        PursuitState s = new PursuitState();
        s.dive = dive;
        loop(bot, () -> pursuitTick(bot, target, s));
    }

    private static boolean pursuitTick(EntityPlayerMPFake bot, ServerPlayerEntity target, PursuitState s) {
        if (s.budget-- <= 0 || !target.isAlive()) {
            bot.setPlayerInput(PlayerInput.DEFAULT);
            if (bot.isGliding()) {
                bot.stopGliding();
            }
            return false;
        }

        double dist = distance(bot, target);

        // NOTE: no velocity zeroing here. dampHorizontalVelocity already
        // cancels sub-0.3 drift every tick; wiping X/Z unconditionally
        // erased real knockback (explosions, melee) so the bot "didn't
        // take knockback" during pursuit.
        Vec3d vel = bot.getVelocity();
        double impactSpeed = Math.max(-vel.y, Math.sqrt(vel.x * vel.x + vel.z * vel.z));

        // Track the glide apex so we know how far the bot has really
        // dropped - a mace smash only counts after an actual fall
        if (!s.dropped) {
            s.peakY = Double.isNaN(s.peakY) ? bot.getY() : Math.max(s.peakY, bot.getY());
        }
        double fallen = Double.isNaN(s.peakY) ? bot.fallDistance : s.peakY - bot.getY();

        // Elytra stun slam: a fast full-charge glide arrival counts as
        // a smash even without 3 blocks of altitude drop - impact speed
        // (dive + closure) is converted into an equivalent fall value
        // slamFall is ONLY the swing-timing gate: impact speed tells us a
        // committed dive arrived, but it must NOT feed fallDistance -
        // vanilla fallDistance only counts real vertical drop, and
        // horizontal speed can't be converted into mace bonus damage.
        double slamFall = Math.max(fallen, impactSpeed * 3.0);

        // Only attack after the elytra has been ditched for the
        // chestplate AND the bot has actually dropped - attacking while
        // gliding or before falling far enough is never a smash
        if (s.dropped && dist <= 3.6 && slamFall >= 4.0) {
            aimAtChest(bot, target);
            if (smashHit(bot, target, fallen)) {
                s.attacks++;
            }
            if (s.attacks >= 8) {
                // Burst done - switch back to pearls to disengage/bounce away
                select(bot, SLOT_PEARL);
                bot.setPlayerInput(PlayerInput.DEFAULT);
                return false;
            }
            return true;
        }

        Vec3d aim = intercept(bot, target, s.dropped ? 1.2 : 2.0, 22.0);
        double tx = aim.x, ty = aim.y, tz = aim.z;
        look(bot, yawTo(bot, tx, tz), pitchTo(bot, tx, ty, tz));

        if (!s.dropped) {
            if (dist <= 4.2) {
                // Close enough: ditch the elytra for the chestplate and
                // stop gliding so the mace hit lands as a smash
                s.dropped = true;
                equipChestplate(bot);
                bot.stopGliding();
                bot.setPlayerInput(PlayerInput.DEFAULT);
            } else if (bot.isOnGround()) {
                if (s.dive && !s.launched) {
                    // Ground start for a dive: hop and seed forward
                    // momentum so the elytra catches on the way down -
                    // same as a player jumping off a ledge to fly
                    s.launched = true;
                    ensureElytra(bot);
                    deployGlide(bot, tx, tz);
                    bot.jump();
                } else if (dist > 1.4) {
                    // Landed short of the target: walk in instead of
                    // redeploying the elytra. Jump+glide+land every tick at
                    // floor level is a bounce loop vanilla can't produce.
                    walkStep(bot, tx, tz);
                }
            } else {
                // Elytra mode: force the gliding flag and let vanilla
                // elytra physics do ALL the movement - yaw/pitch aim at
                // the predicted target only. Pitch steeper than the
                // direct line keeps closure speed up for a faster dive.
                ensureElytra(bot);
                if (!bot.isGliding()) {
                    bot.startGliding();
                    deployGlide(bot, tx, tz);
                    if (s.deployTicks++ == 0) {
                        bot.jump(); // space press for the deploy animation
                    }
                } else {
                    s.deployTicks = 0;
                }
                glideInput(bot);
                Vec3d pos = bot.getEntityPos();
                Vec3d dir = aim.subtract(pos);
                double d = dir.length();
                if (d > 0.05) {
                    // Aim a few degrees below the direct line so the
                    // glide trades altitude for speed toward the target.
                    // Clamp the dive: past ~55° down vanilla elytra
                    // plummets vertically and loses all horizontal
                    // speed - the bot would face the target but stall
                    // straight down instead of closing in.
                    bot.setPitch(Math.min(pitchTo(bot, tx, ty - d * 0.12, tz), 55f));
                }
                bot.setPlayerInput(PlayerInput.DEFAULT);
                // debugGlide(bot, "pursuit"); // mace-only glide logging disabled
            }
        } else if (bot.isOnGround()) {
            // Landed short of the target - walk the rest of the way in,
            // but keep personal space so hitboxes never overlap
            if (dist > 1.4) {
                walkStep(bot, tx, tz);
            }
        } else {
            // Airborne & dropped: steer with velocity only - Y is left
            // to real gravity so fallDistance builds up for the smash.
            // X/Z only redirect the momentum the dive already built -
            // a falling body has almost no air control in vanilla, so
            // we must never inject horizontal speed it doesn't have.
            double mdx = tx - bot.getX();
            double mdz = tz - bot.getZ();
            double hd = Math.sqrt(mdx * mdx + mdz * mdz);
            double curSpeed = Math.sqrt(vel.x * vel.x + vel.z * vel.z);
            if (hd > 0.3 && curSpeed > 0.05) {
                double speed = Math.min(curSpeed, 1.1);
                bot.setVelocity(mdx / hd * speed, vel.y, mdz / hd * speed);
            } else {
                bot.setVelocity(vel.x, vel.y, vel.z);
            }
        }
        return true;
    }

    /**
     * Sword breach swap: swings the netherite sword while pearls or wind
     * charges are on cooldown. The next {@link #plan} call then fires the
     * pearl catch as soon as cooldowns are ready again.
     */
    private static void startSwordRush(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        int[] swings = {0};
        int[] ticks = {0};
        loop(bot, () -> swordRushTick(bot, target, swings, ticks));
    }

    /**
     * Selects the sword slot when a sword is actually present; otherwise
     * leaves the current weapon alone so the bot still swings something
     * instead of selecting an empty hand.
     */
    private static void selectSword(EntityPlayerMPFake bot) {
        if (findSlot(bot, Items.NETHERITE_SWORD) >= 0) {
            select(bot, SLOT_SWORD);
        }
    }

    private static boolean swordRushTick(EntityPlayerMPFake bot, ServerPlayerEntity target, int[] swings, int[] ticks) {
        ticks[0]++;
        if (!target.isAlive() || swings[0] >= 6 || ticks[0] > 60 || distance(bot, target) > 4.5) {
            // Ground fighting with no pearl catch: keep the sword out -
            // no attribute swap to the mace while trading on the floor
            selectSword(bot);
            return false;
        }
        if (bot.isGliding()) {
            bot.stopGliding();
        }
        aimAtChest(bot, target);
        selectSword(bot);
        // Strafe weave while on cooldown - SMP players circle, they
        // don't stand still trading hits
        strafeStep(bot, target, ticks[0]);
        // Jump-crit: swing only while falling so hits crit
        if (bot.isOnGround()) {
            bot.jump();
            return true;
        }
        if (bot.getVelocity().y <= 0.0 && bot.getAttackCooldownProgress(0.5f) >= 0.9f) {
            swings[0]++;
            bot.attack(target);
        }
        return true;
    }

    /**
     * Strafe approach for when pearls can't be thrown and the target is
     * out of sword range: closes distance via {@link #approach} while
     * weaving perpendicular with {@link #strafeStep}, so the bot doesn't
     * walk a predictable straight line. Ends when pearls recharge, the
     * target enters sword range, or the budget runs out - plan() then
     * picks the catch or sword rush.
     */
    private static void startStrafeApproach(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        int[] ticks = {0};
        loop(bot, () -> {
            ticks[0]++;
            double hd = horizDist(bot, target);
            // Bot ended up well above the target and out of reach:
            // hand back to plan() so the elytra dive branch fires
            boolean heightAdv = bot.isOnGround()
                    && bot.getY() - target.getY() >= 4.0 && hd > 4.5;
            if (!target.isAlive() || ticks[0] > 200 || hd <= 5.0 || pearlReady(bot) || heightAdv) {
                return false; // back to plan - catch or sword rush takes over
            }
            // Closing in on cooldown: sword out, no mace swap
            if (findSlot(bot, Items.NETHERITE_SWORD) >= 0) {
                select(bot, SLOT_SWORD);
            }
            strafeStep(bot, target, ticks[0]);
            approach(bot, target, 1.6);
            return true;
        });
    }

    /**
     * One strafe step perpendicular to the target, flipping direction
     * every 12 ticks, with a slight radial correction to hold ~2-3
     * blocks of spacing. Ground only - airborne movement is physics.
     */
    private static void strafeStep(EntityPlayerMPFake bot, ServerPlayerEntity target, int tick) {
        if (!bot.isOnGround()) {
            return;
        }
        double dx = target.getX() - bot.getX();
        double dz = target.getZ() - bot.getZ();
        double hd = Math.sqrt(dx * dx + dz * dz);
        if (hd < 0.5) {
            return;
        }
        double dir = ((tick / 12) % 2 == 0) ? 1.0 : -1.0;
        // Perpendicular offset point ~2 blocks out, plus radial pull
        // when drifting too far or too close
        double radial = hd > 3.2 ? 0.8 : (hd < 2.0 ? -0.6 : 0.0);
        walkStep(bot,
                bot.getX() + (-dz / hd) * dir * 2.0 + dx / hd * radial * 2.0,
                bot.getZ() + ( dx / hd) * dir * 2.0 + dz / hd * radial * 2.0);
    }

    // ------------------------------------------------------------------
    // Wait loops: close distance until a condition is met, then continue
    // ------------------------------------------------------------------

    /**
     * Re-pushes a tick each server tick until {@code done} is true (or the
     * budget runs out), then runs {@code onDone}. Keeps closing distance
     * the whole time via {@link net.zhengzhengyiyi.ai.flight.ElytraFlight#approach}
     * instead of standing still.
     */
    private static void waitUntil(EntityPlayerMPFake bot, ServerPlayerEntity target, int maxWait,
            double closingSpeed, BooleanSupplier done, Runnable onDone) {
        int[] left = {maxWait};
        loop(bot, () -> {
            approach(bot, target, closingSpeed);
            if (done.getAsBoolean() || --left[0] <= 0) {
                onDone.run();
                return false;
            }
            return true;
        });
    }

    private static boolean ownPearlLanded(EntityPlayerMPFake bot) {
        return findPearl(bot, true) == null && PEARL.ticksSince(bot) > 4;
    }

    private static boolean pearlNearTarget(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        Entity pearl = findPearl(bot, true);
        boolean landed = pearl == null && PEARL.ticksSince(bot) > 4;
        // Pearl within 3 blocks of the target = about to land on them
        boolean near = pearl != null && dist(
                pearl.getX(), pearl.getY(), pearl.getZ(),
                target.getX(), target.getY() + 1.0, target.getZ()) < 3.0;
        boolean arrived = landed && distance(bot, target) <= 4.5;
        return near || arrived;
    }

    // ------------------------------------------------------------------
    // Projectile catch solver
    // ------------------------------------------------------------------

    /**
     * Aims the wind charge at the bot's own pearl so the boost connects.
     *
     * Simulates the pearl's real arc (gravity 0.03, drag 0.99, thrown at
     * 1.5 b/t) for 30 ticks, then for every candidate intercept tick
     * simulates the charge's real flight (accelerates toward ~2 b/t along
     * its launch direction) and scores the miss distance, preferring
     * higher intercepts for more smash height. The charge is aimed along
     * the winning direction - mostly upward since the pearl is above, so
     * the boost launches it steeply.
     *
     * Falls back to straight-up aim when no pearl entity is found.
     */
    private static void aimChargeAtPearl(EntityPlayerMPFake bot) {
        Entity pearl = findPearl(bot, true);
        if (pearl == null) {
            look(bot, bot.getYaw(), -88f);
            return;
        }

        // Projectiles spawn at eye height, not entity origin
        Vec3d bpos = bot.getEntityPos().add(0, 1.55, 0);

        // Pearl path: v = (v + (0,-0.03,0)) * 0.99, then pos += v
        Vec3d[] pearlPath = new Vec3d[31];
        Vec3d pv = pearl.getVelocity();
        Vec3d pp = pearl.getEntityPos();
        for (int t = 0; t <= 30; t++) {
            pearlPath[t] = pp;
            pv = pv.add(0, -0.03, 0).multiply(0.99);
            pp = pp.add(pv);
        }

        double bestScore = Double.MAX_VALUE;
        Vec3d bestDir = null;
        for (int t = 4; t <= 30; t++) {
            Vec3d targetPos = pearlPath[t];
            Vec3d to = targetPos.subtract(bpos);
            double dist = to.length();
            // Unreachable if the charge can't cover the distance in t ticks
            if (dist < 0.5 || dist / t > 2.0) {
                continue;
            }
            Vec3d dir = to.normalize();
            // Charge path: v = (v*0.95) + dir(v)*0.1 each tick (speed
            // grows from 1.5 toward ~2.0), then pos += v
            Vec3d cv = dir.multiply(1.5);
            Vec3d cp = bpos;
            for (int i = 0; i < t; i++) {
                cv = cv.multiply(0.95).add(cv.normalize().multiply(0.1));
                cp = cp.add(cv);
            }
            double miss = cp.distanceTo(targetPos);
            // Small bonus for higher intercepts = more height for the smash
            double score = miss - targetPos.y * 0.02;
            if (score < bestScore) {
                bestScore = score;
                bestDir = dir;
            }
        }

        if (bestDir == null) {
            // No reachable intercept - aim at where the pearl will be
            // ~12 ticks out so the charge at least travels upward with it
            bestDir = pearlPath[12].subtract(bpos).normalize();
        }
        double hd = Math.sqrt(bestDir.x * bestDir.x + bestDir.z * bestDir.z);
        look(bot, (float) Math.toDegrees(Math.atan2(bestDir.z, bestDir.x)) - 90.0f,
                (float) Math.toDegrees(Math.atan2(-bestDir.y, hd)));
    }

    // ------------------------------------------------------------------
    // Combat
    // ------------------------------------------------------------------

    /**
     * Performs a melee hit through the vanilla attack path, choosing mace
     * vs sword vs axe automatically:
     *
     * - Shield up in melee range: axe first (disables the shield).
     * - Real drop > 1.5 blocks (or a dive that just touched down): mace
     *   smash - {@code fallDistance} is set so the game's own mace logic
     *   performs the real smash (damage, Breach, knockback, density).
     * - Otherwise: sword (sharpness V melee beats a charge-less mace tap).
     *
     * Only swings at (nearly) full charge - attack() resets the cooldown
     * internally and damage scales with charge, so spam clicks would only
     * deal minimum damage.
     *
     * @return true if an attack was performed this tick
     */
    private static boolean smashHit(EntityPlayerMPFake bot, ServerPlayerEntity target) {
        return smashHit(bot, target, -1.0);
    }

    private static boolean smashHit(EntityPlayerMPFake bot, ServerPlayerEntity target, double fall) {
        if (bot.isGliding()) {
            bot.stopGliding();
        }
        // Stun-slam follow-up: an axe hit queued this - fire the mace
        // exactly 1 tick later, ignoring the attack cooldown, while the
        // shield-disable window is still open. Stale entries (>10 ticks,
        // e.g. the swing loop ended) are dropped.
        Integer slamAge = STUN_SLAM_AGE.get(bot);
        if (slamAge != null) {
            if (bot.age < slamAge) {
                return false;
            }
            boolean stale = bot.age > slamAge + 10;
            STUN_SLAM_AGE.remove(bot);
            if (!stale) {
                aimAtChest(bot, target);
                // Same rule as smashHit: mace only on a real >4-block
                // fall, otherwise the follow-up is a sword hit
                double stunFall = bot.isOnGround()
                        ? landingDrop(bot)
                        : Math.max(Math.max(bot.fallDistance, -bot.getVelocity().y * 5.0), landingDrop(bot));
                if (stunFall > 4.0) {
                    select(bot, SLOT_MACE);
                    bot.fallDistance = (float) Math.max(bot.fallDistance, stunFall);
                } else {
                    select(bot, SLOT_SWORD);
                }
                bot.attack(target);
                return true;
            }
        }
        if (bot.getAttackCooldownProgress(0.5f) < 0.85f) {
            return false;
        }
        // Shield up in melee range: crack it with the axe first. An axe
        // hit disables the shield for several seconds, so the follow-up
        // swings land unblocked. This check lives here (not just plan())
        // so mid-sequence shield raises - e.g. right after a pearl catch
        // - still get answered.
        if (target.isBlocking() && horizDist(bot, target) <= 4.5
                && findSlot(bot, Items.NETHERITE_AXE) >= 0) {
            select(bot, SLOT_AXE);
            bot.attack(target);
            // Queue the mace stun-slam for exactly 1 tick from now -
            // inside the shield-disable window, cooldown ignored
            STUN_SLAM_AGE.put(bot, bot.age + 1);
            return true;
        }
        if (fall < 0) {
            // Real drop only - no fake floor. A bot that just pearl-landed
            // has fallDistance ~0 and near-zero downward velocity.
            fall = Math.max(bot.fallDistance, -bot.getVelocity().y * 5.0);
        }
        // On the ground ONLY a real recent landing drop counts. The
        // explicit dive value (slamFall) stays high forever after
        // touchdown - frozen glide apex + impact speed - and every
        // jump-crit hop resets ticksOnGround, so it used to mace-swap on
        // every hop landing. Airborne, explicit + measured both count.
        double effectiveFall = bot.isOnGround()
                ? landingDrop(bot)
                : Math.max(fall, landingDrop(bot));
        double minFall = 4.0;
        if (effectiveFall <= minFall || (bot.isOnGround() && ticksOnGround(bot) > 8)) {
            select(bot, SLOT_SWORD);
            bot.attack(target);
            return true;
        }
        select(bot, SLOT_MACE);
        bot.fallDistance = (float) Math.max(bot.fallDistance, effectiveFall);
        bot.attack(target);
        return true;
    }

    /**
     * Every-tick weapon gate: the bot may only HOLD the mace while it is
     * actually falling more than 4 blocks. Any other state - grounded,
     * walking, small hops, pearl flight below the threshold - forces the
     * sword back into hand. Runs before the script tick so a stale mace
     * selection never survives a tick.
     */
    public static void enforceWeaponGate(EntityPlayerMPFake bot) {
        if (bot == null || bot.getMainHandStack().getItem() != Items.MACE) {
            return;
        }
        if (currentDrop(bot) <= 4.0) {
            select(bot, SLOT_SWORD);
        }
    }

    // ------------------------------------------------------------------
    // Loop / scheduling primitives
    // ------------------------------------------------------------------

    @FunctionalInterface
    private interface LoopBody {
        /** @return true to schedule the next tick, false to end the loop */
        boolean run();
    }

    /**
     * Pushes a tick that re-pushes itself every server tick until
     * {@code body} returns false. This is the repush pattern every
     * maneuver loop is built on.
     */
    private static void loop(EntityPlayerMPFake bot, LoopBody body) {
        push(bot, act(() -> {
            if (body.run()) {
                loop(bot, body);
            }
        }));
    }

    // ------------------------------------------------------------------
    // Item / inventory helpers
    // ------------------------------------------------------------------

    private static ActionArray.Action act(ActionArray.ActionCallback callback) {
        return ActionArray.Action.of(callback);
    }

    private static void push(EntityPlayerMPFake bot, ActionArray.Action... actions) {
        MaceScript.actionsFor(bot).pushTick(actions);
    }

    private static void select(EntityPlayerMPFake bot, int slot) {
        bot.getInventory().setSelectedSlot(slot);
        bot.setCurrentHand(Hand.MAIN_HAND);
    }

    private static void throwSelected(EntityPlayerMPFake bot) {
        ItemStack stack = bot.getMainHandStack();
        if (stack.isEmpty()) {
            return;
        }
        bot.interactionManager.interactItem(bot, bot.getEntityWorld(), stack, Hand.MAIN_HAND);
    }

    private static void throwItem(EntityPlayerMPFake bot, int slot) {
        select(bot, slot);
        throwSelected(bot);
    }

    private static boolean pearlReady(EntityPlayerMPFake bot) {
        return PEARL.ready(bot) && findSlot(bot, Items.ENDER_PEARL) >= 0;
    }

    private static boolean windReady(EntityPlayerMPFake bot) {
        return WIND.ready(bot) && findSlot(bot, Items.WIND_CHARGE) >= 0;
    }

    /**
     * Count of wind charges in the hotbar stack that contains them.
     */
    private static int windCount(EntityPlayerMPFake bot) {
        int slot = findSlot(bot, Items.WIND_CHARGE);
        return slot < 0 ? 0 : bot.getInventory().getStack(slot).getCount();
    }

    /**
     * Finds a hotbar slot (0-8) containing the item, or -1.
     */
    private static int findSlot(EntityPlayerMPFake bot, Item item) {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (stack.getItem() == item && stack.getCount() > 0) {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------
    // Entity scans
    // ------------------------------------------------------------------

    /**
     * Finds an ender pearl entity. {@code own=true} returns the bot's pearl,
     * {@code own=false} returns a pearl thrown by another player.
     */
    private static Entity findPearl(EntityPlayerMPFake bot, boolean own) {
        World world = bot.getEntityWorld();
        if (world == null) {
            return null;
        }
        Box box = bot.getBoundingBox().expand(160.0);
        for (Entity e : world.getEntitiesByClass(Entity.class, box,
                en -> en.getType() == EntityType.ENDER_PEARL)) {
            if (e instanceof ProjectileEntity projectile) {
                Entity owner = projectile.getOwner();
                if (own && owner == bot) {
                    return e;
                }
                if (!own && owner != null && owner != bot && owner.isPlayer()) {
                    return e;
                }
            }
        }
        return null;
    }

    private static Entity findEnemyPearl(EntityPlayerMPFake bot) {
        return findPearl(bot, false);
    }

    /**
     * Item-use cooldown tracker. Static state survives bot respawns while
     * {@code bot.age} restarts at 0, so a new bot resets the tracker or the
     * item would stay "on cooldown" for thousands of ticks.
     */
    private static final class Cooldown {
        private final int ticks;
        // Per-bot: a shared lastAge would let one bot's throw put every
        // other bot on cooldown (and vice versa).
        private final Map<EntityPlayerMPFake, Integer> lastAge = new WeakHashMap<>();

        Cooldown(int ticks) {
            this.ticks = ticks;
        }

        boolean ready(EntityPlayerMPFake bot) {
            int age = lastAge.getOrDefault(bot, -1000);
            if (bot.age < age) {
                age = -1000;
            }
            return bot.age - age >= ticks;
        }

        void mark(EntityPlayerMPFake bot) {
            lastAge.put(bot, bot.age);
        }

        int ticksSince(EntityPlayerMPFake bot) {
            return bot.age - lastAge.getOrDefault(bot, -1000);
        }
    }
}

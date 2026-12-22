package net.zhengzhengyiyi.ai.modes.mace;

import carpet.patches.EntityPlayerMPFake;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.zhengzhengyiyi.ai.flight.ElytraFlight;

/**
 * Mace bot movement behavior (elytra flight + mace attacks)
 */
public class MaceMovement {
    private EntityPlayerMPFake bot;
    private int lastCloseJumpAge = -100;

    public MaceMovement(EntityPlayerMPFake bot) {
        this.bot = bot;
    }
    
    public void setBot(EntityPlayerMPFake bot) {
        this.bot = bot;
    }
    
    public void setDifficulty(String difficulty) {
        // Mace bot is not affected by difficulty
    }
    
    public void moveTowards(ServerPlayerEntity target) {
        dampHorizontalVelocity();
        // Mace weapon gate: the bot may only hold the mace while falling
        // more than 4 blocks - anything else forces the sword
        MaceManeuver.enforceWeaponGate(bot);

        // Pearl escapes are time-critical: abort whatever the script is
        // doing the tick an enemy pearl appears
        if (target != null && MaceManeuver.tryEmergencyChase(bot, target)) {
            MaceScript.actionsFor(bot).runNextTick();
            return;
        }

        // Scripted mode: the bot's own action array drives both movement and
        // combat. Run the head tick once, then it is deleted. When the array
        // runs dry the built-in movement below takes over again.
        if (MaceScript.isActive(bot)) {
            // Damp BEFORE the script tick: it resets the vanilla movement
            // inputs (forwardSpeed etc.) to zero, then the script sets the
            // values it wants for the coming entity tick (e.g. forwardSpeed
            // = 1 while gliding). Running it after would erase them.
            MaceScript.actionsFor(bot).runNextTick();
            return;
        }

        if (target == null || !target.isAlive()) {
            return;
        }

        // Script idle: let the maneuver director queue the next pearl-catch
        // sequence. If it pushed ticks, run the head tick right away.
        MaceManeuver.plan(bot, target);
        dampHorizontalVelocity();
        if (MaceScript.isActive(bot)) {
            MaceScript.actionsFor(bot).runNextTick();
            return;
        }

        // Built-in AI: make sure no leftover scripted flight input remains
        bot.setPlayerInput(net.minecraft.util.PlayerInput.DEFAULT);
        dampHorizontalVelocity();

        double botX = bot.getX();
        double botY = bot.getY();
        double botZ = bot.getZ();
        double targetX = target.getX();
        double targetY = target.getY();
        double targetZ = target.getZ();
        
        double dx = targetX - botX;
        double dy = targetY - botY;
        double dz = targetZ - botZ;
        double fullDistance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double horizontalDistance = Math.sqrt(dx * dx + dz * dz);

        // Look at target (yaw + head/body yaw stay in sync so the
        // rendered head matches the direction it actually travels)
        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0f;
        float pitch = (float) Math.toDegrees(Math.atan2(-(targetY - botY), horizontalDistance));
        ElytraFlight.look(bot, yaw, pitch);

        // Default walking: move toward the target on the ground using the
        // same setPosition model as the other bot modes. Never walk while
        // gliding, mid pearl-catch, or being knocked back - the setPosition
        // step would fight the knockback velocity and net motion toward
        // the target looks like reversed knockback.
        net.minecraft.util.math.Vec3d vel = bot.getVelocity();
        double horizSpeed = Math.sqrt(vel.x * vel.x + vel.z * vel.z);
        // 1.4 = personal space: any closer and the hitboxes overlap and
        // vanilla entity collision starts shoving the target
        if (horizontalDistance > 1.4 && bot.isOnGround() && !bot.isGliding() && horizSpeed < 0.3) {
            double speed = Math.min(0.26, horizontalDistance);
            bot.setPosition(new net.minecraft.util.math.Vec3d(
                botX + dx / horizontalDistance * speed,
                botY,
                botZ + dz / horizontalDistance * speed));
        }
        
        // Hop at most once per 12 ticks when close - calling jump() every
        // tick just bunny-hops the bot on the floor
        if (fullDistance <= 2.0 && bot.isOnGround() && bot.age - lastCloseJumpAge >= 12) {
            bot.jump();
            lastCloseJumpAge = bot.age;
        }

        // Never stop attacking: this built-in path only runs when plan()
        // queued nothing (script idle). If the target is in melee reach,
        // swing whatever is held at full charge - covers every stall case
        // (missing sword slot, cooldown edge cases, dead loops).
        if (horizontalDistance <= 3.4 && bot.getAttackCooldownProgress(0.5f) >= 0.9f) {
            bot.attack(target);
        }
    }

    /**
     * Zeroes horizontal velocity. Scripted movement uses setPosition, which
     * ignores velocity, but the game's travel() still applies leftover
     * knockback/explosion momentum - causing reversed drift after a missed
     * pearl catch until it decays naturally.
     */
    private void dampHorizontalVelocity() {
        // Track real airtime/landing drops every tick - smashHit uses this
        // to tell a genuine dive-landing apart from stale fallDistance.
        ElytraFlight.track(bot);
        // isGliding() is only an entity flag - it does NOT check the chest
        // slot. A flag left over after the elytra->chestplate swap keeps
        // travelGliding recomputing velocity from yaw/pitch every tick, so
        // the bot "flies" on stale aim even without elytra. Force-clear it
        // whenever the flag is set but elytra isn't equipped or we've landed.
        if (bot.isGliding()
                && (bot.isOnGround()
                    || bot.getEquippedStack(EquipmentSlot.CHEST).getItem() != Items.ELYTRA)) {
            bot.stopGliding();
        }
        // Only cancel tiny residual drift. Real knockback (melee hits,
        // explosions) produces horizontal speeds well above this and must
        // be allowed to play out - zeroing it every tick made hits look
        // like reversed knockback since the bot kept walking toward you.
        // Never damp while gliding: calcGlidingVelocity legitimately
        // produces sub-0.3 horizontal speed early in a glide, and
        // zeroing it here erases the momentum the elytra is building.
        net.minecraft.util.math.Vec3d v = bot.getVelocity();
        double horizSpeed = Math.sqrt(v.x * v.x + v.z * v.z);
        if (!bot.isGliding() && horizSpeed > 0.0 && horizSpeed < 0.3) {
            bot.setVelocity(0.0, v.y, 0.0);
        }

        // Reset the vanilla movement inputs every tick. travel() builds its
        // move vector from (sidewaysSpeed, upwardSpeed, forwardSpeed) - these
        // are what actually drive walking AND elytra glide speed
        // (calcGlidingVelocity scales the look direction by their length).
        // setPlayerInput does NOT feed them (it only affects minecart input),
        // so scripted ticks must set them explicitly; anything not set here
        // would keep stale input and drift.
        bot.forwardSpeed = 0f;
        bot.sidewaysSpeed = 0f;
        bot.upwardSpeed = 0f;
    }
}
package net.zhengzhengyiyi.ai.modes.mace;

import carpet.patches.EntityPlayerMPFake;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Shared action array for the mace bot.
 *
 * Both {@link MaceMovement} and {@link MaceAction} read from the bot's own
 * {@link ActionArray}: each server tick the head tick's action list runs once
 * (in array order, earlier conflict key wins) and is then deleted. Callbacks
 * may push new ticks onto the array while running, so a task can wait
 * for something to finish and then schedule its own follow-up actions.
 *
 * The arrays are kept per-bot: with several mace bots alive a single shared
 * queue would let one bot's {@code moveTowards} consume another bot's
 * scheduled ticks, corrupting both maneuvers.
 */
public final class MaceScript {

    private static final Map<EntityPlayerMPFake, ActionArray> BY_BOT = new WeakHashMap<>();

    private MaceScript() {
    }

    /**
     * Returns the action array owned by {@code bot}, creating it on first use.
     */
    public static ActionArray actionsFor(EntityPlayerMPFake bot) {
        return BY_BOT.computeIfAbsent(bot, k -> new ActionArray());
    }

    /**
     * Whether the bot's script currently has ticks waiting to run. While
     * active, the mace bot's built-in movement/combat logic is bypassed.
     */
    public static boolean isActive(EntityPlayerMPFake bot) {
        ActionArray actions = BY_BOT.get(bot);
        return actions != null && !actions.isEmpty();
    }

    /**
     * Drops every pending tick for {@code bot} and returns it to its
     * built-in AI.
     */
    public static void clear(EntityPlayerMPFake bot) {
        ActionArray actions = BY_BOT.get(bot);
        if (actions != null) {
            actions.clear();
        }
    }
}

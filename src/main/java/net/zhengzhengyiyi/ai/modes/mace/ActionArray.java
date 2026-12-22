package net.zhengzhengyiyi.ai.modes.mace;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Action array for the mace bot.
 *
 * Stores a script as an array of ticks, where each tick is an array of action
 * callbacks:
 *
 *   tick[0] = [ actionA, actionB ]
 *   tick[1] = [ actionC ]
 *   tick[2] = [ actionD, actionE ]
 *
 * Actions inside one tick run in array order. If two actions in the same tick
 * share a conflict key, only the earlier one executes — the later one is
 * skipped. Conflict keys are per-tick, so the same key can be reused on
 * different ticks.
 *
 * The ticks are kept in one total list (a queue). {@link #runNextTick()}
 * executes the head tick's actions and then deletes that tick's action list,
 * so each tick's actions only exist until the tick has passed.
 *
 * This class only stores and schedules callbacks; nothing executes until
 * {@link #runTick(int)} or {@link #runNextTick()} is called.
 */
public class ActionArray {

    /**
     * A single stored action callback.
     */
    @FunctionalInterface
    public interface ActionCallback {
        void run();
    }

    /**
     * One action inside a tick: a callback plus the conflict key used to
     * decide which actions may run together.
     */
    public static final class Action {
        private final String conflictKey;
        private final ActionCallback callback;

        private Action(String conflictKey, ActionCallback callback) {
            this.conflictKey = conflictKey;
            this.callback = callback;
        }

        /**
         * Creates an action. {@code conflictKey} identifies what this action
         * conflicts with — two actions with the same key never run in the
         * same tick (the earlier array entry wins). Pass {@code null} for an
         * action that never conflicts and always runs.
         */
        public static Action of(String conflictKey, ActionCallback callback) {
            return new Action(conflictKey, callback);
        }

        /**
         * Creates an action with no conflict key; it always runs.
         */
        public static Action of(ActionCallback callback) {
            return new Action(null, callback);
        }

        public String conflictKey() {
            return conflictKey;
        }

        public ActionCallback callback() {
            return callback;
        }
    }

    private final List<List<Action>> ticks = new ArrayList<>();

    /**
     * Pushes a new tick onto the end of the total tick list.
     */
    public void pushTick(Action... actions) {
        addTick(actions);
    }

    /**
     * Appends a new tick containing the given actions, in order.
     */
    public void addTick(Action... actions) {
        List<Action> tick = new ArrayList<>(actions.length);
        for (Action action : actions) {
            if (action != null) {
                tick.add(action);
            }
        }
        ticks.add(tick);
    }

    /**
     * Sets the actions for an existing tick index, growing the array with
     * empty ticks if needed.
     */
    public void setTick(int tickIndex, Action... actions) {
        while (ticks.size() <= tickIndex) {
            ticks.add(new ArrayList<>());
        }
        List<Action> tick = new ArrayList<>(actions.length);
        for (Action action : actions) {
            if (action != null) {
                tick.add(action);
            }
        }
        ticks.set(tickIndex, tick);
    }

    /**
     * Returns the actions stored for a tick, or an empty list if the index is
     * out of range.
     */
    public List<Action> getTick(int tickIndex) {
        if (tickIndex < 0 || tickIndex >= ticks.size()) {
            return List.of();
        }
        return ticks.get(tickIndex);
    }

    public int tickCount() {
        return ticks.size();
    }

    /**
     * Returns the total tick list itself, so callers can inspect or replace
     * the whole script at once.
     */
    public List<List<Action>> getTicks() {
        return ticks;
    }

    /**
     * Replaces the whole tick list with the given array of ticks.
     */
    public void setTicks(List<? extends List<Action>> newTicks) {
        ticks.clear();
        if (newTicks == null) {
            return;
        }
        for (List<Action> tick : newTicks) {
            List<Action> copy = new ArrayList<>();
            if (tick != null) {
                for (Action action : tick) {
                    if (action != null) {
                        copy.add(action);
                    }
                }
            }
            ticks.add(copy);
        }
    }

    public boolean isEmpty() {
        return ticks.isEmpty();
    }

    /**
     * Whether there is a next tick waiting to be executed.
     */
    public boolean hasNext() {
        return !ticks.isEmpty();
    }

    /**
     * Returns the actions of the next tick that {@link #runNextTick()} would
     * execute, without removing them.
     */
    public List<Action> peekNextTick() {
        return ticks.isEmpty() ? List.of() : ticks.get(0);
    }

    public void clear() {
        ticks.clear();
    }

    /**
     * Executes the next tick's actions in array order, then deletes that
     * tick's action list from the total array.
     *
     * Returns the number of actions that actually ran, or 0 if the array is
     * empty.
     */
    public int runNextTick() {
        if (ticks.isEmpty()) {
            return 0;
        }
        return executeTick(ticks.remove(0));
    }

    /**
     * Executes one tick's actions in array order.
     *
     * For each action, if its conflict key was already used by an earlier
     * action in this same tick, the action is skipped. Returns the number of
     * actions that actually ran.
     */
    public int runTick(int tickIndex) {
        if (tickIndex < 0 || tickIndex >= ticks.size()) {
            return 0;
        }
        return executeTick(ticks.get(tickIndex));
    }

    private int executeTick(List<Action> tick) {
        Set<String> usedConflictKeys = new HashSet<>();
        int executed = 0;

        for (Action action : tick) {
            String key = action.conflictKey();
            if (key != null) {
                if (!usedConflictKeys.add(key)) {
                    continue; // earlier action with same key already ran
                }
            }
            action.callback().run();
            executed++;
        }

        return executed;
    }
}

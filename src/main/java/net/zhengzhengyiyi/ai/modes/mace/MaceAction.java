package net.zhengzhengyiyi.ai.modes.mace;

import carpet.patches.EntityPlayerMPFake;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * Mace bot combat action - all mace combat goes through the scripted
 * maneuvers in {@link MaceManeuver} / {@link MaceScript#ACTIONS}.
 */
public class MaceAction {
    private EntityPlayerMPFake bot;

    public MaceAction(EntityPlayerMPFake bot) {
        this.bot = bot;
    }
    
    public void setBot(EntityPlayerMPFake bot) {
        this.bot = bot;
    }
    
    public void performCombat(ServerPlayerEntity target, double distance) {
        // Default hitting is disabled - only the scripted maneuvers attack.
    }
}

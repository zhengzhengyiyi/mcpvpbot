package net.zhengzhengyiyi.ai.modes.mace;

import carpet.patches.EntityPlayerMPFake;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKeys;

/**
 * Mace bot armor and inventory setup (elytra + mace)
 */
public class MaceArmorSetup {
    public static void setup(EntityPlayerMPFake bot) {
        // Clear inventory
        for (int i = 0; i < 36; i++) {
            bot.getInventory().setStack(i, ItemStack.EMPTY);
        }
        
        // Create netherite armor
        ItemStack helmet = new ItemStack(Items.NETHERITE_HELMET);
        ItemStack chestplate = new ItemStack(Items.NETHERITE_CHESTPLATE);
        ItemStack leggings = new ItemStack(Items.NETHERITE_LEGGINGS);
        ItemStack boots = new ItemStack(Items.NETHERITE_BOOTS);

        ItemStack netherite_sword = new ItemStack(Items.NETHERITE_SWORD);
        netherite_sword.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.SHARPNESS), 5);
        netherite_sword.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.BREACH), 3);

        // Add enchantments
        helmet.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.PROTECTION), 4);
        chestplate.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.PROTECTION), 4);
        leggings.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.PROTECTION), 4);
        boots.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.PROTECTION), 4);

        boots.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.FEATHER_FALLING), 4);

        helmet.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.UNBREAKING), 5);
        chestplate.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.UNBREAKING), 5);
        leggings.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.UNBREAKING), 5);
        boots.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.UNBREAKING), 5);

        // Create elytra
        ItemStack elytra = new ItemStack(Items.ELYTRA);
        elytra.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.UNBREAKING), 5);

        // Create mace
        ItemStack mace = new ItemStack(Items.MACE);
        mace.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.UNBREAKING), 5);
        mace.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.BREACH), 3);
        mace.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.WIND_BURST), 1);

        // Create ender pearls
        ItemStack enderPearls = new ItemStack(Items.ENDER_PEARL, 64);
        ItemStack wind_charges = new ItemStack(Items.WIND_CHARGE, 64);

        // Netherite axe for shield breaks (stun slam) and a totem in offhand
        ItemStack axe = new ItemStack(Items.NETHERITE_AXE);
        axe.addEnchantment(bot.getEntityWorld().getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.UNBREAKING), 5);

        // Equip armor
        bot.equipStack(EquipmentSlot.HEAD, helmet);
        bot.equipStack(EquipmentSlot.CHEST, elytra); // Elytra replaces chestplate
        bot.equipStack(EquipmentSlot.LEGS, leggings);
        bot.equipStack(EquipmentSlot.FEET, boots);

        // Add items to inventory
        bot.getInventory().setStack(1, mace);
        bot.getInventory().setStack(0, chestplate);
        bot.getInventory().setStack(2, netherite_sword);
        bot.getInventory().setStack(4, enderPearls);
        bot.getInventory().setStack(5, wind_charges);
        bot.getInventory().setStack(3, axe);
        bot.equipStack(EquipmentSlot.OFFHAND, new ItemStack(Items.TOTEM_OF_UNDYING));

        bot.getInventory().setStack(10, enderPearls);
        bot.getInventory().setStack(11, wind_charges);
        bot.getInventory().setStack(12, enderPearls);
        bot.getInventory().setStack(13, wind_charges);
        bot.getInventory().setStack(14, enderPearls);
        bot.getInventory().setStack(15, wind_charges);
    }
}
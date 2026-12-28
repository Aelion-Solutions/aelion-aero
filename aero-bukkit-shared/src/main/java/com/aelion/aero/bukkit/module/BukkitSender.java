package com.aelion.aero.bukkit.module;

import com.aelion.aero.module.ModulePlayer;
import com.aelion.aero.module.ModuleSender;
import com.aelion.aero.module.ModuleText;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

class BukkitSender implements ModuleSender {

    private final CommandSender sender;

    BukkitSender(CommandSender sender) {
        this.sender = sender;
    }

    static BukkitSender of(CommandSender sender) {
        return sender instanceof Player ? new OfPlayer((Player) sender) : new BukkitSender(sender);
    }

    @Override
    public String name() {
        return sender.getName();
    }

    @Override
    public boolean hasPermission(String permission) {
        return sender.hasPermission(permission);
    }

    @Override
    public void send(ModuleText text) {
        if (sender instanceof Player) {
            try {
                ((Player) sender).spigot().sendMessage(components(text));
                return;
            } catch (LinkageError e) {
                // CraftBukkit without Spigot has no clickable chat, so send the text alone.
            }
        }
        sender.sendMessage(text.legacyText());
    }

    static BaseComponent[] components(ModuleText text) {
        List<BaseComponent> all = new ArrayList<BaseComponent>();
        for (ModuleText.Part part : text.parts()) {
            // One parent per part, so that clicks and colours end where the part ends.
            TextComponent parent = new TextComponent(TextComponent.fromLegacyText(part.text()));
            if (part.click() != null) {
                parent.setClickEvent(new ClickEvent(
                        ClickEvent.Action.valueOf(part.click().name()), part.clickValue()));
            }
            if (part.hover() != null) {
                parent.setHoverEvent(new HoverEvent(
                        HoverEvent.Action.SHOW_TEXT, TextComponent.fromLegacyText(part.hover())));
            }
            all.add(parent);
        }
        return all.toArray(new BaseComponent[0]);
    }

    /** A sender who is a player. */
    static final class OfPlayer extends BukkitSender implements ModulePlayer {

        private final UUID id;

        OfPlayer(Player player) {
            super(player);
            this.id = player.getUniqueId();
        }

        @Override
        public UUID id() {
            return id;
        }
    }
}

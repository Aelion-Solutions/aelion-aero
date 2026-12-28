package com.aelion.aero.velocity.module;

import com.aelion.aero.module.ModulePlayer;
import com.aelion.aero.module.ModuleSender;
import com.aelion.aero.module.ModuleText;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

class VelocitySender implements ModuleSender {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

    private final CommandSource source;

    VelocitySender(CommandSource source) {
        this.source = source;
    }

    static VelocitySender of(CommandSource source) {
        return source instanceof Player player ? new OfPlayer(player) : new VelocitySender(source);
    }

    @Override
    public String name() {
        return "CONSOLE";
    }

    @Override
    public boolean hasPermission(String permission) {
        return source.hasPermission(permission);
    }

    @Override
    public void send(ModuleText text) {
        source.sendMessage(component(text));
    }

    static Component component(ModuleText text) {
        TextComponent.Builder all = Component.text();
        for (ModuleText.Part part : text.parts()) {
            // One parent per part, so that clicks and colours end where the part ends.
            TextComponent.Builder parent = Component.text().append(LEGACY.deserialize(part.text()));
            if (part.click() != null) {
                parent.clickEvent(switch (part.click()) {
                    case RUN_COMMAND -> ClickEvent.runCommand(part.clickValue());
                    case SUGGEST_COMMAND -> ClickEvent.suggestCommand(part.clickValue());
                    case OPEN_URL -> ClickEvent.openUrl(part.clickValue());
                });
            }
            if (part.hover() != null) {
                parent.hoverEvent(HoverEvent.showText(LEGACY.deserialize(part.hover())));
            }
            all.append(parent);
        }
        return all.build();
    }

    /** A sender who is a player. */
    static final class OfPlayer extends VelocitySender implements ModulePlayer {

        private final Player player;

        OfPlayer(Player player) {
            super(player);
            this.player = player;
        }

        @Override
        public String name() {
            return player.getUsername();
        }

        @Override
        public UUID id() {
            return player.getUniqueId();
        }
    }
}

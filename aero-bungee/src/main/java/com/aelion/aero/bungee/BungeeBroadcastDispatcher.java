package com.aelion.aero.bungee;

import com.aelion.aero.common.control.BroadcastText;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import com.aelion.aero.common.control.ControlBroadcastResponse;
import java.util.Set;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.Title;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.connection.ProxiedPlayer;

/**
 * Broadcast / title / actionbar dispatcher for BungeeCord & Waterfall proxies,
 * supporting both MiniMessage tags and legacy {@code &}/{@code §}/hex codes cleanly.
 */
final class BungeeBroadcastDispatcher {

    private final ProxyServer proxy;

    BungeeBroadcastDispatcher(ProxyServer proxy) {
        this.proxy = proxy;
    }

    ControlBroadcastResponse dispatch(ControlBroadcastRequest request) {
        ControlBroadcastRequest.Type type = request.resolvedType();
        if (type == null) {
            type = ControlBroadcastRequest.Type.CHAT;
        }
        Set<String> targets = request.normalizedTargets();
        boolean targeted = !targets.isEmpty();

        String legacyMessage = BroadcastText.toLegacySection(request.getMessage(), true);
        BaseComponent messageComp = TextComponent.fromLegacy(legacyMessage);
        Title titleObj = null;
        if (type == ControlBroadcastRequest.Type.TITLE) {
            String legacySubtitle = BroadcastText.toLegacySection(request.getSubtitle(), true);
            titleObj = proxy.createTitle()
                    .title(messageComp)
                    .subTitle(TextComponent.fromLegacy(legacySubtitle))
                    .fadeIn(BroadcastText.msToTicks(request.effectiveFadeInMs()))
                    .stay(BroadcastText.msToTicks(request.effectiveStayMs()))
                    .fadeOut(BroadcastText.msToTicks(request.effectiveFadeOutMs()));
        }

        int delivered = 0;
        for (ProxiedPlayer player : proxy.getPlayers()) {
            if (!ControlBroadcastRequest.matchesTarget(targets, player.getUniqueId(), player.getName())) {
                continue;
            }
            if (type == ControlBroadcastRequest.Type.CHAT) {
                player.sendMessage(ChatMessageType.CHAT, messageComp);
            } else if (type == ControlBroadcastRequest.Type.TITLE) {
                titleObj.send(player);
            } else {
                player.sendMessage(ChatMessageType.ACTION_BAR, messageComp);
            }
            delivered++;
        }
        return ControlBroadcastResponse.ok(delivered, type, targeted);
    }
}

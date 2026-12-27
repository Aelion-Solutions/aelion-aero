package com.aelion.aero.bungee;

import com.aelion.aero.common.control.BroadcastText;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import com.aelion.aero.common.control.ControlBroadcastResponse;
import java.util.List;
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
        BaseComponent messageComp = fromLegacyVisualOnly(legacyMessage);
        Title titleObj = null;
        if (type == ControlBroadcastRequest.Type.TITLE) {
            String legacySubtitle = BroadcastText.toLegacySection(request.getSubtitle(), true);
            titleObj = proxy.createTitle()
                    .title(messageComp)
                    .subTitle(fromLegacyVisualOnly(legacySubtitle))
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

    /**
     * Converts legacy {@code §}-formatted text into a {@link BaseComponent} tree with all
     * auto-linkified {@code ClickEvent}, {@code HoverEvent}, and {@code insertion} actions
     * recursively stripped so untrusted URLs in chat, kick reasons, or broadcasts cannot become
     * clickable {@code OPEN_URL} phishing links.
     */
    static BaseComponent fromLegacyVisualOnly(String legacyText) {
        BaseComponent root = TextComponent.fromLegacy(legacyText == null ? "" : legacyText);
        stripInteractiveEvents(root);
        return root;
    }

    private static void stripInteractiveEvents(BaseComponent component) {
        if (component == null) {
            return;
        }
        component.setClickEvent(null);
        component.setHoverEvent(null);
        component.setInsertion(null);
        List<BaseComponent> extra = component.getExtra();
        if (extra != null) {
            for (BaseComponent child : extra) {
                stripInteractiveEvents(child);
            }
        }
    }
}

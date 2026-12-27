package com.aelion.aero.velocity;

import com.aelion.aero.common.control.BroadcastText;
import com.aelion.aero.common.control.ControlBroadcastRequest;
import com.aelion.aero.common.control.ControlBroadcastResponse;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.time.Duration;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import net.kyori.adventure.title.Title;

/**
 * Native Adventure MiniMessage broadcast/title/actionbar dispatcher for Velocity,
 * restricted to visual-only MiniMessage tags (no click, hover, insertion, selector, nbt, font).
 */
final class VelocityBroadcastDispatcher {

    private static final MiniMessage SAFE_MINI_MESSAGE = MiniMessage.builder()
            .tags(TagResolver.builder()
                    .resolvers(
                            StandardTags.color(),
                            StandardTags.decorations(),
                            StandardTags.gradient(),
                            StandardTags.rainbow(),
                            StandardTags.reset(),
                            StandardTags.newline())
                    .build())
            .build();

    private final ProxyServer proxy;

    VelocityBroadcastDispatcher(ProxyServer proxy) {
        this.proxy = proxy;
    }

    ControlBroadcastResponse dispatch(ControlBroadcastRequest request) {
        ControlBroadcastRequest.Type type = request.resolvedType();
        if (type == null) {
            type = ControlBroadcastRequest.Type.CHAT;
        }
        Set<String> targets = request.normalizedTargets();
        boolean targeted = !targets.isEmpty();

        Component messageComp = parse(request.getMessage());
        Title titleObj = null;
        if (type == ControlBroadcastRequest.Type.TITLE) {
            Component subtitleComp = parse(request.getSubtitle());
            Title.Times times = Title.Times.times(
                    Duration.ofMillis(request.effectiveFadeInMs()),
                    Duration.ofMillis(request.effectiveStayMs()),
                    Duration.ofMillis(request.effectiveFadeOutMs()));
            titleObj = Title.title(messageComp, subtitleComp, times);
        }

        int delivered = 0;
        for (Player player : proxy.getAllPlayers()) {
            if (!ControlBroadcastRequest.matchesTarget(targets, player.getUniqueId(), player.getUsername())) {
                continue;
            }
            if (type == ControlBroadcastRequest.Type.CHAT) {
                player.sendMessage(messageComp);
            } else if (type == ControlBroadcastRequest.Type.TITLE) {
                player.showTitle(titleObj);
            } else {
                player.sendActionBar(messageComp);
            }
            delivered++;
        }
        return ControlBroadcastResponse.ok(delivered, type, targeted);
    }

    static Component parse(String raw) {
        if (raw == null || raw.isEmpty()) {
            return Component.empty();
        }
        return SAFE_MINI_MESSAGE.deserialize(BroadcastText.toSafeMiniMessage(raw));
    }

    /**
     * Deserializes a MiniMessage string already sanitized and placeholder-escaped by
     * {@code ShutdownMessageFormatter#formatMiniMessage} using the visual-only resolver.
     */
    static Component deserializeSafeMiniMessage(String safeMiniMessage) {
        if (safeMiniMessage == null || safeMiniMessage.isEmpty()) {
            return Component.empty();
        }
        return SAFE_MINI_MESSAGE.deserialize(safeMiniMessage);
    }
}

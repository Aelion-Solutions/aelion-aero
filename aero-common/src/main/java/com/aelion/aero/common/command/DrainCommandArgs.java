package com.aelion.aero.common.command;

import com.aelion.aero.common.util.Strings;
import java.util.Locale;

/**
 * Pure parser for {@code /ae drain}, {@code /aes drain}, {@code /ae maintenance}, and
 * {@code /aes maintenance} operator CLI arguments.
 */
public final class DrainCommandArgs {

    public static final int DEFAULT_COUNTDOWN_SECONDS = 10;

    private DrainCommandArgs() {
    }

    public static final class DrainRequest {
        private final boolean valid;
        private final String error;
        private final boolean cancel;
        private final String target;
        private final boolean targetIsExplicitGroup;
        private final String targetGroup;
        private final int countdownSeconds;

        private DrainRequest(
                boolean valid,
                String error,
                boolean cancel,
                String target,
                boolean targetIsExplicitGroup,
                String targetGroup,
                int countdownSeconds
        ) {
            this.valid = valid;
            this.error = error;
            this.cancel = cancel;
            this.target = target;
            this.targetIsExplicitGroup = targetIsExplicitGroup;
            this.targetGroup = targetGroup;
            this.countdownSeconds = countdownSeconds;
        }

        public static DrainRequest invalid(String error) {
            return new DrainRequest(false, error, false, null, false, null, 0);
        }

        public boolean isValid() {
            return valid;
        }

        public String error() {
            return error;
        }

        public boolean isCancel() {
            return cancel;
        }

        public String target() {
            return target;
        }

        public boolean targetIsExplicitGroup() {
            return targetIsExplicitGroup;
        }

        public String targetGroup() {
            return targetGroup;
        }

        public int countdownSeconds() {
            return countdownSeconds;
        }
    }

    public static final class MaintenanceRequest {
        private final boolean valid;
        private final String error;
        private final boolean enabled;
        private final String group;

        private MaintenanceRequest(boolean valid, String error, boolean enabled, String group) {
            this.valid = valid;
            this.error = error;
            this.enabled = enabled;
            this.group = group;
        }

        public static MaintenanceRequest invalid(String error) {
            return new MaintenanceRequest(false, error, false, null);
        }

        public boolean isValid() {
            return valid;
        }

        public String error() {
            return error;
        }

        public boolean enabled() {
            return enabled;
        }

        public String group() {
            return group;
        }
    }

    /**
     * Parse drain CLI arguments ({@code args[0]} is {@code "drain"}).
     *
     * <ul>
     *   <li>Proxy: {@code /ae drain <server|group|group:<name>|self> [targetGroup] [countdownSec]}
     *       or {@code /ae drain cancel [server|group:<name>|self]}
     *       or {@code /ae drain <server|group> cancel}</li>
     *   <li>Backend: {@code /aes drain [targetGroup] [countdownSec]} or {@code /aes drain cancel}</li>
     * </ul>
     */
    public static DrainRequest parseDrain(String[] args, boolean proxy) {
        if (!proxy) {
            return parseBackendDrain(args);
        }
        return parseProxyDrain(args);
    }

    private static DrainRequest parseProxyDrain(String[] args) {
        if (args == null || args.length < 2 || Strings.isBlank(args[1])) {
            return DrainRequest.invalid(null);
        }
        String first = args[1].trim();
        if ("cancel".equalsIgnoreCase(first)) {
            if (args.length < 3 || Strings.isBlank(args[2])) {
                return new DrainRequest(true, null, true, "self", false, null, 0);
            }
            String rawTarget = args[2].trim();
            String explicitGroup = MassTransferPlanner.extractPrefixedValue(rawTarget, "group");
            if (explicitGroup != null) {
                if (explicitGroup.isEmpty()) {
                    return DrainRequest.invalid("Group name cannot be empty.");
                }
                return new DrainRequest(true, null, true, explicitGroup, true, null, 0);
            }
            return new DrainRequest(true, null, true, stripServerPrefix(rawTarget), false, null, 0);
        }

        boolean explicitGroup = false;
        String target = first;
        String groupVal = MassTransferPlanner.extractPrefixedValue(first, "group");
        if (groupVal != null) {
            if (groupVal.isEmpty()) {
                return DrainRequest.invalid("Group name cannot be empty.");
            }
            explicitGroup = true;
            target = groupVal;
        } else {
            target = stripServerPrefix(first);
        }

        if (args.length >= 3 && "cancel".equalsIgnoreCase(args[2].trim())) {
            return new DrainRequest(true, null, true, target, explicitGroup, null, 0);
        }

        String targetGroup = null;
        int countdown = DEFAULT_COUNTDOWN_SECONDS;

        if (args.length == 3 && Strings.isNotBlank(args[2])) {
            String third = args[2].trim();
            Integer maybeSeconds = tryParseNonNegativeInt(third);
            if (maybeSeconds != null) {
                countdown = maybeSeconds.intValue();
            } else {
                targetGroup = unwrapGroupArg(third);
            }
        } else if (args.length >= 4) {
            if (Strings.isNotBlank(args[2])) {
                targetGroup = unwrapGroupArg(args[2].trim());
            }
            Integer parsed = tryParseNonNegativeInt(args[3].trim());
            if (parsed == null) {
                return DrainRequest.invalid("Invalid countdown seconds: " + args[3]);
            }
            countdown = parsed.intValue();
        }

        return new DrainRequest(true, null, false, target, explicitGroup, targetGroup, countdown);
    }

    private static DrainRequest parseBackendDrain(String[] args) {
        if (args == null || args.length < 2 || Strings.isBlank(args[1])) {
            return new DrainRequest(true, null, false, "self", false, null, DEFAULT_COUNTDOWN_SECONDS);
        }
        String second = args[1].trim();
        if ("cancel".equalsIgnoreCase(second)) {
            return new DrainRequest(true, null, true, "self", false, null, 0);
        }
        String targetGroup = null;
        int countdown = DEFAULT_COUNTDOWN_SECONDS;
        if (args.length == 2) {
            Integer maybeSeconds = tryParseNonNegativeInt(second);
            if (maybeSeconds != null) {
                countdown = maybeSeconds.intValue();
            } else {
                targetGroup = unwrapGroupArg(second);
            }
        } else {
            targetGroup = unwrapGroupArg(second);
            Integer parsed = tryParseNonNegativeInt(args[2].trim());
            if (parsed == null) {
                return DrainRequest.invalid("Invalid countdown seconds: " + args[2]);
            }
            countdown = parsed.intValue();
        }
        return new DrainRequest(true, null, false, "self", false, targetGroup, countdown);
    }

    /**
     * Parse maintenance CLI arguments ({@code args[0]} is {@code "maintenance"}).
     *
     * <p>Syntax: {@code /ae maintenance <on|off> [group]} or {@code /aes maintenance <on|off>}.
     */
    public static MaintenanceRequest parseMaintenance(String[] args, boolean proxy) {
        if (args == null || args.length < 2 || Strings.isBlank(args[1])) {
            return MaintenanceRequest.invalid(null);
        }
        String mode = args[1].trim().toLowerCase(Locale.ROOT);
        boolean enabled;
        if ("on".equals(mode) || "enable".equals(mode) || "true".equals(mode)) {
            enabled = true;
        } else if ("off".equals(mode) || "disable".equals(mode) || "false".equals(mode)) {
            enabled = false;
        } else {
            return MaintenanceRequest.invalid(null);
        }
        String group = null;
        if (args.length >= 3 && Strings.isNotBlank(args[2])) {
            if (!proxy) {
                return MaintenanceRequest.invalid("Group maintenance is only supported on proxy servers.");
            }
            group = unwrapGroupArg(args[2].trim());
            if (Strings.isBlank(group)) {
                return MaintenanceRequest.invalid("Group name cannot be empty.");
            }
        }
        return new MaintenanceRequest(true, null, enabled, group);
    }

    private static String stripServerPrefix(String raw) {
        String val = MassTransferPlanner.extractPrefixedValue(raw, "server");
        return val != null ? val : raw;
    }

    private static String unwrapGroupArg(String raw) {
        String val = MassTransferPlanner.extractPrefixedValue(raw, "group");
        return val != null ? val : raw;
    }

    private static Integer tryParseNonNegativeInt(String raw) {
        if (Strings.isBlank(raw)) {
            return null;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            return val >= 0 ? Integer.valueOf(val) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

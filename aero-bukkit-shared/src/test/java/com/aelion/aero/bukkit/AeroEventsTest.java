package com.aelion.aero.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.api.FleetSnapshot;
import com.aelion.aero.bukkit.event.AeroDrainEvent;
import com.aelion.aero.bukkit.event.AeroFleetUpdateEvent;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class AeroEventsTest {

    @Test
    void fleetUpdateEventExposesImmutableSnapshotFieldsAndIsSync() {
        FleetServerSnapshot srv = new FleetServerSnapshot(
                "s1", "lobby-1", "running", "paper", "online", 5, 50,
                "g1", "Lobby", true, "lobby-1", "Welcome", "LOBBY");
        FleetGroupSnapshot grp = new FleetGroupSnapshot(
                "g1", "Lobby", "running", 5, 50, 1, "online", Collections.singletonList(srv));
        FleetSnapshot snap = new FleetSnapshot(
                Collections.singletonList(srv),
                Collections.singletonList(grp),
                1_700_000_000_000L);

        AeroFleetUpdateEvent event = new AeroFleetUpdateEvent(snap);
        assertFalse(event.isAsynchronous());
        assertSame(AeroFleetUpdateEvent.getHandlerList(), event.getHandlers());
        assertEquals(1_700_000_000_000L, event.getFetchedAtMillis());
        assertEquals(1, event.getServers().size());
        assertEquals("LOBBY", event.getServers().get(0).customState());
        assertEquals(1, event.getGroups().size());
        assertSame(snap, event.getSnapshot());
        assertThrows(UnsupportedOperationException.class, () -> event.getServers().clear());
        assertThrows(UnsupportedOperationException.class, () -> event.getGroups().clear());
    }

    @Test
    void drainEventExposesDrainMetadataAndIsSync() {
        AeroDrainEvent enter = new AeroDrainEvent(true, "rolling deploy", 15, "lobby");
        assertFalse(enter.isAsynchronous());
        assertSame(AeroDrainEvent.getHandlerList(), enter.getHandlers());
        assertTrue(enter.isDraining());
        assertEquals("rolling deploy", enter.getReason());
        assertEquals(15, enter.getCountdownSeconds());
        assertEquals("lobby", enter.getTargetGroup());

        AeroDrainEvent exit = new AeroDrainEvent(false, null, -5, null);
        assertFalse(exit.isDraining());
        assertEquals("", exit.getReason());
        assertEquals(0, exit.getCountdownSeconds());
        assertNull(exit.getTargetGroup());
    }

    @Test
    void externalClassLoaderCannotConstructForgedEventsAndMotdIsSanitized() throws Exception {
        ClassLoader spoofLoader = new ClassLoader(AeroEventsTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (ForgedEventCaller.class.getName().equals(name)) {
                    String res = name.replace('.', '/') + ".class";
                    try (java.io.InputStream in = getParent().getResourceAsStream(res)) {
                        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                        }
                        byte[] bytes = out.toByteArray();
                        Class<?> c = defineClass(name, bytes, 0, bytes.length);
                        if (resolve) {
                            resolveClass(c);
                        }
                        return c;
                    } catch (Exception e) {
                        throw new ClassNotFoundException(name, e);
                    }
                }
                return super.loadClass(name, resolve);
            }
        };
        Class<?> spoofCls = spoofLoader.loadClass(ForgedEventCaller.class.getName());
        Runnable forgeFleet = (Runnable) spoofCls.getConstructor(boolean.class).newInstance(Boolean.TRUE);
        Runnable forgeDrain = (Runnable) spoofCls.getConstructor(boolean.class).newInstance(Boolean.FALSE);
        assertThrows(SecurityException.class, forgeFleet::run);
        assertThrows(SecurityException.class, forgeDrain::run);

        // MotdTracker sanitization caps length and strips NUL/control chars while preserving newlines.
        StringBuilder hugeMotd = new StringBuilder("Line1\u0000\u0007\n");
        for (int i = 0; i < 1000; i++) {
            hugeMotd.append('A');
        }
        String sanitized = MotdTracker.sanitizeMotd(hugeMotd.toString());
        assertEquals(MotdTracker.MAX_MOTD_LENGTH, sanitized.length());
        assertFalse(sanitized.contains("\u0000"));
        assertFalse(sanitized.contains("\u0007"));
        assertTrue(sanitized.startsWith("Line1\n"));
    }

    public static final class ForgedEventCaller implements Runnable {
        private final boolean fleet;

        public ForgedEventCaller(boolean fleet) {
            this.fleet = fleet;
        }

        @Override
        public void run() {
            if (fleet) {
                new AeroFleetUpdateEvent(FleetSnapshot.empty());
            } else {
                new AeroDrainEvent(true, "forged", 0, null);
            }
        }
    }

    @Test
    void fleetServiceExposesFourArgUpdateGameStateDefaultDelegate() throws Exception {
        java.lang.reflect.Method m = com.aelion.aero.api.AeroFleetService.class.getMethod(
                "updateGameState", String.class, boolean.class, String.class, String.class);
        assertEquals(void.class, m.getReturnType());

        final java.util.concurrent.atomic.AtomicReference<String> state = new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<Boolean> joinable = new java.util.concurrent.atomic.AtomicReference<>();
        com.aelion.aero.api.AeroFleetService stub = new com.aelion.aero.api.AeroFleetService() {
            @Override public boolean isConfigured() { return true; }
            @Override public void refresh() {}
            @Override public java.util.List<FleetServerSnapshot> listServers() { return Collections.emptyList(); }
            @Override public java.util.List<FleetGroupSnapshot> listGroups() { return Collections.emptyList(); }
            @Override public boolean connectPlayer(java.util.UUID id, String s) { return false; }
            @Override public boolean kickPlayer(java.util.UUID id, String msg) { return false; }
            @Override public boolean transferToServer(java.util.UUID id, String s) { return false; }
            @Override public boolean transferToGroup(java.util.UUID id, String g) { return false; }
            @Override public void setLocalState(String s) { state.set(s); }
            @Override public void setLocalJoinable(boolean j) { joinable.set(j); }
        };
        stub.updateGameState("INGAME", false, "bedwars-4x2", "Arena");
        assertEquals("INGAME", state.get());
        assertEquals(Boolean.FALSE, joinable.get());
    }
}

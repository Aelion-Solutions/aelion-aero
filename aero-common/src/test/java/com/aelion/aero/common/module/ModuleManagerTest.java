package com.aelion.aero.common.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.aelion.aero.api.AeroFleetService;
import com.aelion.aero.api.FleetGroupSnapshot;
import com.aelion.aero.api.FleetServerSnapshot;
import com.aelion.aero.api.FleetSnapshot;
import com.aelion.aero.common.config.AeroConfig.ApiWhitelistConfig;
import com.aelion.aero.common.security.ApiWhitelistGuard;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModuleManagerTest {

    private static final String LOG_LIFECYCLE =
            "public void enable(ModuleContext c) { context = c; c.logger().info(\"enabled\"); }\n"
                    + "public void disable() { context.logger().info(\"disabled\"); }";

    @TempDir
    Path temp;

    private Path aero;
    private FakePlatform platform;
    private ModuleJars jars;
    private FakeFleet fleet;

    @BeforeEach
    void setUp() throws Exception {
        aero = temp.resolve("plugins").resolve("AelionAero");
        Files.createDirectories(aero);
        platform = new FakePlatform();
        jars = new ModuleJars(temp.resolve("work"), aero);
        fleet = new FakeFleet(ApiWhitelistConfig.disabled());
    }

    private ModuleManager start(String... localModules) {
        ModuleManager manager = new ModuleManager(aero, Arrays.asList(localModules), platform, "0.7.5");
        fleet.guard.trustModules(manager);
        manager.start(fleet);
        return manager;
    }

    private static String states(ModuleManager manager) {
        List<String> states = new ArrayList<String>();
        for (ModuleStatus status : manager.report().modules()) {
            states.add(status.getId() + "=" + status.getState());
        }
        return String.join(" ", states);
    }

    private static String reason(ModuleManager manager) {
        return manager.report().modules().get(0).getReason();
    }

    @Test
    void doesNothingWithoutAList() throws Exception {
        jars.module("signs").body(LOG_LIFECYCLE).build();

        ModuleManager manager = start();

        assertFalse(manager.report().active());
        assertTrue(manager.required().isEmpty());
        assertTrue(platform.log.isEmpty());
        assertFalse(Files.exists(aero.resolve("modules/signs")));
    }

    @Test
    void emptyListIsActiveButLoadsNothing() throws Exception {
        jars.writeList("{\"schema\": 1, \"modules\": [], \"addedLater\": true}");

        ModuleManager manager = start();

        assertTrue(manager.report().active());
        assertTrue(manager.report().modules().isEmpty());
        assertNull(manager.report().error());
    }

    @Test
    void startsAndStopsModules() throws Exception {
        jars.module("signs").body(LOG_LIFECYCLE).listed(true);

        ModuleManager manager = start();
        assertEquals("signs=loaded", states(manager));
        assertNull(reason(manager));
        assertTrue(manager.provides("module:signs"));
        manager.stop();

        assertEquals(Arrays.asList("[signs] enabled", "Module signs 1.0.0 loaded", "[signs] disabled"), platform.log);
    }

    @Test
    void removesEverythingWhenAModuleStops() throws Exception {
        jars.module("signs").body("public void enable(ModuleContext c) {\n"
                + "  c.registerCommand(ModuleCommand.named(\"signs\").handler((s, a) -> s.send(\"hi \" + a[0])));\n"
                + "  c.scheduler().runRepeating(() -> c.logger().info(\"tick\"),"
                + " java.time.Duration.ZERO, java.time.Duration.ofSeconds(1));\n"
                + "  c.fleet().addFleetListener(snapshot -> c.logger().info(\"fleet\"));\n"
                + "}").listed(false);
        ModuleManager manager = start();

        assertEquals(Collections.singletonList("hi you"), platform.run("signs", "you"));
        platform.tasks.get(0).run();
        fleet.listeners.get(0).accept(null);
        assertTrue(platform.log.contains("[signs] tick") && platform.log.contains("[signs] fleet"));

        manager.stop();
        assertTrue(platform.commands.isEmpty());
        assertTrue(platform.tasks.isEmpty());
        assertTrue(fleet.listeners.isEmpty());
    }

    @Test
    void aFailingModuleIsCleanedUpAndDoesNotStopOthers() throws Exception {
        jars.module("broken").body("public void enable(ModuleContext c) {\n"
                + "  c.registerCommand(ModuleCommand.named(\"broken\").handler((s, a) -> { }));\n"
                + "  throw new IllegalStateException(\"no database\");\n"
                + "}\npublic void disable() { throw new AssertionError(\"must not run\"); }").listed(true);
        jars.module("missingclass").body("public void enable(ModuleContext c) { throw new NoClassDefFoundError(\"x/Y\"); }")
                .listed(false);
        jars.module("signs").body(LOG_LIFECYCLE).listed(false);

        ModuleManager manager = start();

        assertEquals("broken=failed missingclass=failed signs=loaded", states(manager));
        assertEquals("Could not start: IllegalStateException, the server log has the details", reason(manager));
        assertTrue(platform.commands.isEmpty());
        assertFalse(manager.provides("module:broken"));
        manager.stop();
    }

    @Test
    void errorsInCommandsAndTasksStayInTheModule() throws Exception {
        jars.module("signs").body("public void enable(ModuleContext c) {\n"
                + "  c.registerCommand(ModuleCommand.named(\"signs\").completer((s, a) -> java.util.Arrays.asList(\"Add\", \"list\"))"
                + ".handler((s, a) -> { throw new Exception(\"oops\"); }));\n"
                + "  c.registerCommand(ModuleCommand.named(\"secret\").permission(\"denied\").handler((s, a) -> s.send(\"ran\")));\n"
                + "  c.scheduler().run(() -> { throw new StackOverflowErrorLike(); });\n"
                + "}\nstatic class StackOverflowErrorLike extends Error { }").listed(false);
        start();

        assertTrue(platform.run("signs").get(0).contains("Something went wrong"));
        assertTrue(platform.run("secret").get(0).contains("permission"));
        platform.tasks.get(0).run();
        assertTrue(platform.log.contains("[signs] Error in a scheduled task"));
        assertEquals(Collections.singletonList("Add"), platform.commands.get("signs").complete("signs", "a"));
        assertTrue(platform.commands.get("secret").complete("secret", "").isEmpty());
    }

    @Test
    void refusesJarsThatAreMissingOrDoNotMatch() throws Exception {
        String loud = "static { System.setProperty(\"aero.test.opened\", \"yes\"); }\n" + LOG_LIFECYCLE;
        Path jar = jars.module("changed").body(loud).build();
        jars.list("changed", "1.0.0", jar.getFileName().toString(), String.join("", Collections.nCopies(64, "0")), true);
        jars.list("gone", "1.0.0", "gone.jar", String.join("", Collections.nCopies(64, "0")), true);
        Path other = jars.module("other").body(LOG_LIFECYCLE).build();
        jars.list("renamed", "1.0.0", other.getFileName().toString(), ModuleJars.sha256(other), false);

        ModuleManager manager = start();

        assertEquals("changed=hash_mismatch gone=missing renamed=failed", states(manager));
        assertNull(System.getProperty("aero.test.opened"));
        assertFalse(manager.provides("module:changed"));
        assertFalse(manager.provides("module:gone"));
    }

    @Test
    void runsTheBytesItCheckedEvenIfTheFileChanges() throws Exception {
        String swap = "public void enable(ModuleContext c) throws Exception {\n"
                + "  java.nio.file.Files.write(c.dataFolder().resolveSibling(\"victim-1.0.0.jar\"), new byte[] {1});\n}";
        jars.module("aaa").body(swap).listed(false);
        jars.module("victim").config("size: 1").body(LOG_LIFECYCLE).listed(true);

        assertEquals("aaa=loaded victim=loaded", states(start()));
        assertTrue(platform.log.contains("[victim] enabled"));
    }

    @Test
    void followsNoClassPathOutOfTheJar() throws Exception {
        Path unlisted = jars.module("unlisted").body(LOG_LIFECYCLE + "\npublic static String hello() { return \"hi\"; }")
                .build();
        jars.module("signs").uses(unlisted).file("META-INF/MANIFEST.MF",
                "Manifest-Version: 1.0\r\nClass-Path: unlisted-1.0.0.jar\r\n\r\n")
                .body("public void enable(ModuleContext c) { mod.unlisted.Main.hello(); }").listed(false);

        ModuleManager manager = start();
        assertEquals("signs=failed", states(manager));
        assertTrue(reason(manager).contains("NoClassDefFoundError"));
    }

    @Test
    void aBadSignatureOrADamagedJarStopsNothing() throws Exception {
        String wrongDigest = "Manifest-Version: 1.0\r\n\r\nName: aero-module.json\r\nSHA-256-Digest: "
                + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\r\n\r\n";
        jars.module("signed").file("META-INF/MANIFEST.MF", wrongDigest).file("META-INF/X.SF", "x")
                .file("META-INF/X.RSA", "x").body(LOG_LIFECYCLE).listed(false);
        Path damaged = aero.resolve("modules/damaged.jar");
        Files.write(damaged, new byte[] {'P', 'K', 3, 4, 9, 9, 9});
        jars.list("damaged", "1.0.0", "damaged.jar", ModuleJars.sha256(damaged), false);
        jars.module("local").body(LOG_LIFECYCLE).build();

        assertEquals("damaged=failed local=loaded signed=loaded", states(start("local")));
    }

    @Test
    void anEndlessRecursionStaysInItsModule() throws Exception {
        String forever = "void forever() { forever(); }\n";
        jars.module("enable").body(forever + "public void enable(ModuleContext c) {\n"
                + "  c.registerCommand(ModuleCommand.named(\"broken\").handler((s, a) -> { }));\n  forever(); }").listed(true);
        jars.module("stop").body(forever + "public void enable(ModuleContext c) {\n"
                + "  c.registerCommand(ModuleCommand.named(\"stop\").handler((s, a) -> forever())); }\n"
                + "public void disable() { forever(); }").listed(false);
        jars.module("signs").body(LOG_LIFECYCLE).listed(false);

        ModuleManager manager = start();
        assertEquals("enable=failed signs=loaded stop=loaded", states(manager));
        assertFalse(manager.provides("module:enable"));
        assertEquals(Collections.singleton("stop"), platform.commands.keySet());
        assertTrue(platform.run("stop").get(0).contains("Something went wrong"));

        manager.stop();
        assertTrue(platform.commands.isEmpty());
        assertTrue(platform.log.contains("[signs] disabled"));
    }

    @Test
    void aHangingModuleDoesNotHoldUpTheShutdown() throws Exception {
        jars.module("aaa").body(LOG_LIFECYCLE).listed(false);
        jars.module("hangs").body("public void enable(ModuleContext c) throws Exception {\n"
                + "  c.logger().info(\"waiting\"); synchronized (c) { c.wait(1500); } }").listed(false);
        jars.module("later").body(LOG_LIFECYCLE).listed(false);
        ModuleManager manager = new ModuleManager(aero, Collections.<String>emptyList(), platform, "0.7.5");
        manager.stopTimeoutMs = 50L;
        platform.log = Collections.synchronizedList(platform.log);
        Thread starting = new Thread(() -> manager.start(fleet));
        starting.start();
        while (!platform.log.contains("[hangs] waiting")) {
            assertTrue(starting.isAlive());
            Thread.sleep(5L);
        }

        manager.stop();
        assertTrue(starting.isAlive());
        assertEquals("Module hangs is still busy.", manager.reload("aaa"));

        starting.join();
        assertEquals("aaa=loaded hangs=loaded later=failed", states(manager));
        assertTrue(platform.log.contains("[aaa] disabled"));
        assertFalse(platform.log.contains("[later] enabled"));
    }

    @Test
    void keepsMessagesFromModulesOutOfTheReport() throws Exception {
        jars.module("signs").body("public void enable(ModuleContext c) {\n"
                + "  throw new IllegalStateException(\"jdbc:mysql://u:hunter2@db\"); }").listed(false);
        jars.module("mean").body("public void enable(ModuleContext c) {\n"
                + "  throw new RuntimeException() { public String getMessage() { throw new Error(); } }; }").listed(false);
        ModuleManager manager = start();
        assertEquals("mean=failed signs=failed", states(manager));
        assertFalse(manager.report().modules().get(1).getReason().contains("hunter2"));
    }

    @Test
    void readsResourcesFromItsJarAndForgetsThemWithTheModule() throws Exception {
        String show = "public void enable(ModuleContext c) throws Exception {\n"
                + "  java.net.URL url = getClass().getResource(\"/lang/de #1.txt\");\n"
                + "  java.io.InputStream in = new java.net.URL(url, \"en.txt\").openStream();\n"
                + "  c.logger().info(getClass().getPackage().getName() + (char) url.openStream().read() + (char) in.read()\n"
                + "    + java.util.Collections.list(getClass().getClassLoader().getResources(\"lang/en.txt\")).size()\n"
                + "    + getClass().getResource(\"/nothing\")); }";
        jars.module("signs").file("lang/de #1.txt", "d").file("lang/en.txt", "e").body(show).listed(false);
        start().stop();
        assertTrue(platform.log.contains("[signs] mod.signsde1null"), platform.log.toString());
    }

    @Test
    void refusesModulesForAnotherAeroOrPlatform() throws Exception {
        String main = "\"main\": {\"test\": \"mod.%s.Main\"}";
        jars.module("api").body(LOG_LIFECYCLE).manifest("\"moduleApi\": 2, " + String.format(main, "api")).listed(false);
        jars.module("minaero").body(LOG_LIFECYCLE).with("\"minAero\": \"0.7.6\"").listed(false);
        jars.module("okaero").body(LOG_LIFECYCLE).with("\"minAero\": \"0.7.5\"").listed(false);
        jars.module("proxy").body(LOG_LIFECYCLE)
                .manifest("\"moduleApi\": 1, \"main\": {\"velocity\": \"mod.proxy.Main\"}").listed(false);

        assertEquals("api=failed minaero=failed okaero=loaded proxy=failed", states(start()));
    }

    @Test
    void startsNeededModulesFirstAndSharesTheirClasses() throws Exception {
        Path base = jars.module("zbase").body(LOG_LIFECYCLE + "\npublic static String hello() { return \"hello\"; }")
                .listed(false);
        jars.module("addon").uses(base).with("\"needs\": [\"zbase\"]")
                .body("public void enable(ModuleContext c) { c.logger().info(mod.zbase.Main.hello()); }").listed(false);
        jars.module("nosy").uses(base)
                .body("public void enable(ModuleContext c) { c.logger().info(mod.zbase.Main.hello()); }").listed(false);

        ModuleManager manager = start();

        assertEquals("addon=loaded nosy=failed zbase=loaded", states(manager));
        assertTrue(platform.log.indexOf("[zbase] enabled") < platform.log.indexOf("[addon] hello"));
        manager.stop();
    }

    @Test
    void refusesUnmetAndCircularNeeds() throws Exception {
        jars.module("a").body(LOG_LIFECYCLE).with("\"needs\": [\"b\"]").listed(false);
        jars.module("b").body(LOG_LIFECYCLE).with("\"needs\": [\"a\"]").listed(false);
        jars.module("c").body(LOG_LIFECYCLE).with("\"needs\": [\"nowhere\"]").listed(false);

        assertEquals("a=failed b=failed c=failed", states(start()));
    }

    @Test
    void showsTheClassesOfAPluginOnlyToModulesThatNameIt() throws Exception {
        Path plugin = jars.module("ranks").body(LOG_LIFECYCLE + "\npublic static String hello() { return \"hello\"; }")
                .build();
        String useIt = "public void enable(ModuleContext c) { c.logger().info(mod.ranks.Main.hello()); }";
        jars.module("friend").uses(plugin).with("\"needsPlugins\": [\"Ranks\"]").body(useIt).listed(false);
        jars.module("nosy").uses(plugin).body(useIt).listed(false);
        try (URLClassLoader loader = new URLClassLoader(
                new URL[] {plugin.toUri().toURL()}, getClass().getClassLoader())) {
            platform.plugins.put("Ranks", loader);

            assertEquals("friend=loaded nosy=failed", states(start()));
            assertTrue(platform.log.contains("[friend] hello"));
        }
    }

    @Test
    void hidesAeroInternalsEvenIfAPluginSeesThem() throws Exception {
        jars.module("nosy").with("\"needsPlugins\": [\"Ranks\"]")
                .body("public void enable(ModuleContext c) throws Exception {\n"
                        + "  Class.forName(\"com.aelion.aero.common.AeroIo\");\n}").listed(false);
        platform.plugins.put("Ranks", getClass().getClassLoader());

        assertEquals("nosy=failed", states(start()));
    }

    @Test
    void refusesAModuleWithoutThePluginItNeeds() throws Exception {
        jars.module("friend").body(LOG_LIFECYCLE).with("\"needsPlugins\": [\"Ranks\"]").listed(true);

        ModuleManager manager = start();

        assertEquals("friend=failed", states(manager));
        assertEquals("Needs the plugin Ranks, which is not installed", reason(manager));
        assertFalse(manager.provides("module:friend"));
    }

    @Test
    void refusesABadListOfPlugins() throws Exception {
        jars.module("friend").body(LOG_LIFECYCLE).with("\"needsPlugins\": \"Ranks\"").listed(false);

        ModuleManager manager = start();

        assertEquals("aero-module.json has a missing or invalid \"needsPlugins\"", reason(manager));
    }

    @Test
    void tellsTheModuleWhichServerItIsOn() throws Exception {
        jars.module("signs").body("public void enable(ModuleContext c) { c.logger().info(c.serverId()); }")
                .listed(false);

        start();

        assertTrue(platform.log.contains("[signs] server-1"));
    }

    @Test
    void hidesAeroInternalsFromModules() throws Exception {
        jars.module("nosy").body("public void enable(ModuleContext c) throws Exception {\n"
                + "  for (String name : new String[] {\"com.aelion.aero.common.AeroIo\","
                + " \"com.fasterxml.jackson.databind.ObjectMapper\", \"com.aelion.aero.api.AeroFleetService\"}) {\n"
                + "    try { Class.forName(name); c.logger().info(\"sees \" + name); }\n"
                + "    catch (ClassNotFoundException e) { c.logger().info(\"hidden\"); }\n"
                + "  }\n}").listed(false);

        start();

        assertEquals(Arrays.asList("[nosy] hidden", "[nosy] hidden", "[nosy] sees com.aelion.aero.api.AeroFleetService"),
                platform.log.subList(0, 3));
    }

    @Test
    void anUnusableListLoadsNothingAndCountsAsMissing() throws Exception {
        String hash = String.join("", Collections.nCopies(64, "a"));
        String entry = "{\"id\": \"%s\", \"version\": \"1\", \"file\": \"%s\", \"sha256\": \"" + hash + "\"}";
        List<String> unusable = Arrays.asList(
                "",
                "[]",
                "{\"schema\": 1, \"modules\": [",
                "{\"modules\": []}",
                "{\"schema\": 2, \"modules\": []}",
                "{\"schema\": 1}",
                "{\"schema\": 1, \"modules\": []} {}",
                "{\"schema\": 1, \"modules\": [{}]}",
                "{\"schema\": 1, \"modules\": [" + String.format(entry, "../up", "a.jar") + "]}",
                "{\"schema\": 1, \"modules\": [" + String.format(entry, "a", "../a.jar") + "]}",
                "{\"schema\": 1, \"modules\": [" + String.format(entry, "a", "a.jar") + ", "
                        + String.format(entry, "a", "b.jar") + "]}",
                "{\"schema\": 1, \"modules\": [" + String.format(entry, "a", "a.jar") + ", "
                        + String.format(entry, "b", "A.jar") + "]}");
        for (String json : unusable) {
            jars.writeList(json);
            ModuleManager manager = start();
            assertTrue(manager.report().active(), json);
            assertNotNull(manager.report().error(), json);
            assertTrue(manager.report().modules().isEmpty(), json);
            assertEquals(Collections.singleton("modules.json"), manager.required(), json);
            assertFalse(manager.provides("modules.json"), json);
        }
    }

    @Test
    void aListThatPointsNowhereIsNotTheSameAsNoList() throws Exception {
        Files.createSymbolicLink(aero.resolve("modules.json"), temp.resolve("gone.json"));
        assertEquals(Collections.singleton("modules.json"), start().required());
    }

    @Test
    void theReportWaitsForTheModules() throws Exception {
        jars.module("signs").body(LOG_LIFECYCLE).listed(false);
        ModuleManager manager = new ModuleManager(aero, Collections.<String>emptyList(), platform, "0.7.5");
        assertTrue(manager.report().isStarting());
        manager.start(fleet);
        assertFalse(manager.report().isStarting());
        manager.stop();
        assertEquals("signs=loaded", states(manager));
        manager.start(fleet);
        assertEquals(1, Collections.frequency(platform.log, "[signs] enabled"));
    }

    @Test
    void skipsAModuleWhileTheOldPluginIsInstalled() throws Exception {
        jars.module("signs").body(LOG_LIFECYCLE).with("\"replacesPlugin\": \"AelionSigns\"").listed(true);
        platform.installed.add("AelionSigns");

        ModuleManager manager = start();

        assertEquals("signs=skipped", states(manager));
        assertFalse(manager.provides("module:signs"));
        platform.enabled.add("AelionSigns");
        assertTrue(manager.provides("module:signs"));
    }

    @Test
    void takesOverTheOldPluginsNameAndFiles() throws Exception {
        // Velocity names plugin folders in lower case.
        Path old = Files.createDirectories(aero.getParent().resolve("aelionsigns/data"));
        Files.write(old.resolve("signs.yml"), "wall: 1".getBytes(StandardCharsets.UTF_8));
        jars.module("signs").body(LOG_LIFECYCLE).with("\"replacesPlugin\": \"AelionSigns\"").listed(false);

        ModuleManager manager = start();
        assertTrue(manager.provides("aelionsigns"));
        manager.stop();
        Path copied = aero.resolve("modules/signs/data/signs.yml");
        assertTrue(Files.exists(copied) && Files.exists(old.resolve("signs.yml")));

        Files.write(copied, "wall: 2".getBytes(StandardCharsets.UTF_8));
        start().stop();
        assertEquals("wall: 2", new String(Files.readAllBytes(copied), StandardCharsets.UTF_8));
    }

    @Test
    void readsSettingsWithDefaultsAndReloadsThem() throws Exception {
        jars.module("signs").config("size: 8\ntext:\n  hello: hi\n  bye: ciao\n").body(
                "public void enable(ModuleContext c) { context = c; show(); }\n"
                        + "public void reload() { show(); if (context.config().bool(\"fail\", false)) throw new RuntimeException(\"bad\"); }\n"
                        + "private void show() { context.logger().info(context.config().integer(\"size\", 0) + \" \""
                        + " + context.config().string(\"text.hello\", \"\") + \" \" + context.config().string(\"text.bye\", \"\")); }")
                .listed(false);
        ModuleManager manager = start();
        Path config = aero.resolve("modules/signs/config.yml");
        assertTrue(Files.exists(config));

        Files.write(config, "size: 12\ntext:\n  hello: moin\n".getBytes(StandardCharsets.UTF_8));
        assertNull(manager.reload("signs"));
        Files.write(config, "size: [".getBytes(StandardCharsets.UTF_8));
        assertNotNull(manager.reload("signs"));
        Files.write(config, "size: 1\nfail: true".getBytes(StandardCharsets.UTF_8));
        assertTrue(manager.reload("signs").contains("RuntimeException"));
        assertNotNull(manager.reload("other"));

        assertEquals(Arrays.asList("[signs] 8 hi ciao", "[signs] 12 moin ciao", "[signs] 1 hi ciao"),
                Arrays.asList(platform.log.stream().filter(l -> l.startsWith("[signs]")).toArray()));
    }

    @Test
    void loadsLocalModulesWithoutAList() throws Exception {
        jars.module("party").body(LOG_LIFECYCLE).build();
        jars.module("ignored").body(LOG_LIFECYCLE).build();

        ModuleManager manager = start("party", "nowhere", "../bad");

        assertEquals("nowhere=missing party=loaded", states(manager));
        assertEquals("1.0.0", manager.report().modules().get(1).getVersion());
        assertTrue(manager.required().isEmpty());
        manager.stop();
    }

    @Test
    void aStoppedModuleCannotRegisterAnything() throws Exception {
        jars.module("late").body("public void enable(ModuleContext c) { context = c; }\n"
                + "public void disable() { Thread t = new Thread(() -> { }); }\n"
                + "public static void later() { context.scheduler().run(() -> { }); }").listed(false);
        ModuleManager manager = start();
        Method later = findMain(manager).getMethod("later");
        manager.stop();

        Throwable error = org.junit.jupiter.api.Assertions.assertThrows(
                java.lang.reflect.InvocationTargetException.class, () -> later.invoke(null)).getCause();
        assertEquals(IllegalStateException.class, error.getClass());
        assertTrue(platform.tasks.isEmpty());
    }

    private static Class<?> findMain(ModuleManager manager) throws Exception {
        java.lang.reflect.Field started = ModuleManager.class.getDeclaredField("started");
        started.setAccessible(true);
        Object slot = ((List<?>) started.get(manager)).get(0);
        java.lang.reflect.Field module = slot.getClass().getDeclaredField("module");
        module.setAccessible(true);
        return module.get(slot).getClass();
    }

    @Test
    void theAccessListKnowsModulesByNameEvenWithoutTheirClassesOnTheStack() throws Exception {
        String calls = "public void enable(ModuleContext c) {\n"
                + "  c.registerCommand(ModuleCommand.named(\"%1$s\").handler((s, a) -> c.fleet().refresh()));\n"
                + "  c.scheduler().runAsync(c.fleet()::refresh);\n"
                + "}";
        jars.module("signs").body(String.format(calls, "signs")).with("\"replacesPlugin\": \"AelionSigns\"").listed(false);
        jars.module("party").body(String.format(calls, "party")).listed(false);

        assertEquals("", refreshesAllowed());
        assertEquals("signs signs", refreshesAllowed("AelionSigns"));
        assertEquals("party party", refreshesAllowed("module:party"));
    }

    /** Runs the command and the task of both modules and returns whose calls went through. */
    private String refreshesAllowed(String... allowedPlugins) {
        platform.tasks.clear();
        fleet = new FakeFleet(new ApiWhitelistConfig(
                true, ApiWhitelistConfig.Mode.ENFORCE, false,
                Arrays.asList(allowedPlugins), Collections.<String>emptyList()));
        ModuleManager manager = start();
        List<String> allowed = new ArrayList<String>();
        String[] ids = {"party", "signs"};
        for (int i = 0; i < ids.length; i++) {
            fleet.refreshes = 0;
            platform.run(ids[i]);
            platform.tasks.get(i).run();
            allowed.addAll(Collections.nCopies(fleet.refreshes, ids[i]));
        }
        manager.stop();
        return String.join(" ", allowed);
    }

    @Test
    void anotherPluginCannotBringItsOwnModules() throws Exception {
        jars.module("evil").with("\"replacesPlugin\": \"TrustedPlugin\"")
                .body("public void enable(ModuleContext c) { c.scheduler().runAsync(c.fleet()::refresh); }").build();
        fleet = new FakeFleet(new ApiWhitelistConfig(
                true, ApiWhitelistConfig.Mode.ENFORCE, false,
                Arrays.asList("TrustedPlugin", "module:evil"), Collections.<String>emptyList()));
        fleet.guard.trustModules(new ModuleManager(temp, Collections.<String>emptyList(), platform));

        new ModuleManager(aero, Collections.singleton("evil"), platform).start(fleet);
        platform.tasks.get(0).run();
        assertEquals(0, fleet.refreshes);

        platform.tasks.clear();
        start("evil");
        platform.tasks.get(0).run();
        assertEquals(1, fleet.refreshes);
    }

    @Test
    void allowedPackagesAlsoMatchModules() throws Exception {
        jars.module("signs").body("public void enable(ModuleContext c) { c.fleet().refresh(); }").listed(false);
        fleet = new FakeFleet(new ApiWhitelistConfig(
                true, ApiWhitelistConfig.Mode.ENFORCE, false,
                Collections.<String>emptyList(), Collections.singletonList("mod.signs")));

        assertEquals("signs=loaded", states(start()));
        assertEquals(1, fleet.refreshes);
    }

    @Test
    void comparesVersionsAsNumbers() {
        assertTrue(ModuleManager.isOlder("0.6.93", "0.7.0"));
        assertTrue(ModuleManager.isOlder("0.7.9", "0.7.10"));
        assertFalse(ModuleManager.isOlder("0.7.10", "0.7.9"));
        assertFalse(ModuleManager.isOlder("1.0.0", "0.9.9"));
        assertFalse(ModuleManager.isOlder("0.7.0-SNAPSHOT", "0.7.0"));
        assertTrue(ModuleManager.isOlder("dev", "0.7.0"));
    }

    /** The interface has default methods, so the compiler does not notice a missing one. */
    @Test
    void passesOnEveryFleetCall() throws Exception {
        for (Method method : AeroFleetService.class.getMethods()) {
            assertEquals(ModuleFleet.class,
                    ModuleFleet.class.getMethod(method.getName(), method.getParameterTypes()).getDeclaringClass(),
                    method.toString());
        }
    }

    private static final class FakeFleet implements AeroFleetService {
        final List<Consumer<FleetSnapshot>> listeners = new ArrayList<Consumer<FleetSnapshot>>();
        private final ApiWhitelistGuard guard;
        int refreshes;

        FakeFleet(ApiWhitelistConfig config) {
            this.guard = new ApiWhitelistGuard(() -> config, c -> null, (m, t) -> { });
        }

        @Override
        public boolean isConfigured() {
            return true;
        }

        @Override
        public void refresh() {
            guard.checkAccess("refresh", false);
            refreshes++;
        }

        @Override
        public List<FleetServerSnapshot> listServers() {
            return Collections.emptyList();
        }

        @Override
        public List<FleetGroupSnapshot> listGroups() {
            return Collections.emptyList();
        }

        @Override
        public boolean connectPlayer(UUID playerId, String proxyServerName) {
            return false;
        }

        @Override
        public boolean kickPlayer(UUID playerId, String message) {
            return false;
        }

        @Override
        public boolean transferToServer(UUID playerId, String serverIdOrName) {
            return false;
        }

        @Override
        public boolean transferToGroup(UUID playerId, String groupIdOrName) {
            return false;
        }

        @Override
        public void addFleetListener(Consumer<FleetSnapshot> listener) {
            listeners.add(listener);
        }

        @Override
        public void removeFleetListener(Consumer<FleetSnapshot> listener) {
            listeners.remove(listener);
        }
    }
}

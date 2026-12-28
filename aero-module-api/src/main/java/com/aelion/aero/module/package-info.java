/**
 * API for Aero modules.
 *
 * <p>A module is a JAR with an {@code aero-module.json}. Aero loads it from its {@code modules}
 * folder in a class loader of its own. The module sees the server, {@code com.aelion.aero.api} and
 * this package, but not Aero's other classes or libraries.
 */
package com.aelion.aero.module;

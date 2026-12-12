/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.bootstrap;

import java.util.concurrent.atomic.AtomicInteger;
import org.example.time.TimeController;

public final class RuntimeConfigurationTest {
    public static final class CustomProvider implements RuntimeProvider {
        static final AtomicInteger calls = new AtomicInteger();
        @Override public RuntimeProfile create() {
            calls.incrementAndGet();
            var original = new SimulatedRuntimeProvider().create();
            return new RuntimeProfile(original.entryGate(), original.spotDevice(), original.exitGate(),
                    original.payments(), original.maintenance(), () -> new TimeController() {
                        @Override public long elapsedSeconds(double ignored) { return 17; }
                        @Override public void reset() { }
                    });
        }
    }

    public static void main(String[] args) {
        String provider = System.getProperty("parking.runtimeProvider"), mode = System.getProperty("parking.clock");
        try {
            System.setProperty("parking.runtimeProvider", CustomProvider.class.getName());
            System.setProperty("parking.clock", "simulation");
            var first = RuntimeConfiguration.load();
            var second = RuntimeConfiguration.load();
            check(first.newClock().elapsedSeconds(1) == 17, "configured provider supplies application clock");
            check(first != second && first.entryGate() != second.entryGate(), "applications do not share a mutable runtime singleton");
            check(first.newClock() != first.newClock(), "each consumer receives a separate clock");
            check(CustomProvider.calls.get() == 2, "provider used for each application");
            System.setProperty("parking.runtimeProvider", String.class.getName());
            boolean denied = false;
            try { RuntimeConfiguration.load(); } catch (IllegalArgumentException expected) { denied = true; }
            check(denied, "invalid provider fails clearly instead of silently falling back");
            System.clearProperty("parking.runtimeProvider");
            System.setProperty("parking.clock", "real");
            check(RuntimeConfiguration.load().newClock() instanceof org.example.time.RealTimeClock, "real-time mode selected at startup");
            System.out.println("PASS runtime configuration: 6 assertions");
        } finally {
            restore("parking.runtimeProvider", provider); restore("parking.clock", mode);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) System.clearProperty(key); else System.setProperty(key, value);
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

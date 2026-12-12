/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.bootstrap;

/** Optional -Dparking.runtimeProvider=fully.qualified.Factory, with a public no-argument constructor. */
public final class RuntimeConfiguration {
    private RuntimeConfiguration() { }
    public static RuntimeProfile load() {
        String provider = System.getProperty("parking.runtimeProvider", SimulatedRuntimeProvider.class.getName());
        try {
            return java.util.Objects.requireNonNull(Class.forName(provider).asSubclass(RuntimeProvider.class)
                    .getConstructor().newInstance().create(), "Runtime provider returned null");
        } catch (ReflectiveOperationException | ClassCastException error) {
            throw new IllegalArgumentException("Cannot create parking runtime provider: " + provider, error);
        }
    }
}

package dev.florium.anticheat;

import java.net.URLClassLoader;

/**
 * Paper's PluginClassLoader performs a global plugin lookup before a
 * regular URLClassLoader can inspect the downloaded JAR. That can return
 * stale classes after a plugin reload, or fail on a dependency which is
 * actually bundled in the core. Core-owned packages therefore have to be
 * resolved child-first. Bukkit/Paper and the bootstrap contract remain
 * parent-owned so objects can safely cross the class-loader boundary.
 */
final class CoreClassLoader extends URLClassLoader {

    private static final String BOOTSTRAP_CLASS =
            "dev.florium.anticheat.api.Bootstraper";

    CoreClassLoader(
            java.net.URL[] urls, ClassLoader parent) {
        super(urls, parent);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve)
            throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null && childFirst(name)) {
                try {
                    loaded = findClass(name);
                } catch (ClassNotFoundException ignored) {
                    // Shared and optional dependencies are supplied by
                    // Paper or another plugin through the parent loader.
                }
            }
            if (loaded == null) {
                loaded = super.loadClass(name, false);
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }

    private static boolean childFirst(String name) {
        if (BOOTSTRAP_CLASS.equals(name)
                || "dev.florium.anticheat.api.UpdateController".equals(name)) {
            return false;
        }
        return name.startsWith("dev.florium.anticheat.")
                || name.startsWith("floriumac.shade.")
                || name.startsWith(
                "com.github.retrooper.packetevents.")
                || name.startsWith(
                "io.github.retrooper.packetevents.");
    }
}

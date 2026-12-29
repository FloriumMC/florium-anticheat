package dev.florium.anticheat;

import dev.florium.anticheat.api.config.CoreBranch;
import dev.florium.anticheat.api.Bootstraper;
import dev.florium.anticheat.api.UpdateController;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.net.*;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarFile;
import java.util.logging.Level;

public final class Loader extends JavaPlugin implements UpdateController {

    private static final String CORE_CLASS = "dev.florium.anticheat.FloriumAC";
    private static final String CORE_ENTRY = "dev/florium/anticheat/FloriumAC.class";

    private final AtomicBoolean updateRunning = new AtomicBoolean();
    private volatile CoreHandle core;
    private volatile Runnable updateTask;
    private YamlConfiguration saasConfig;
    private Path coreJar;
    private Path previousJar;
    private Path pendingJar;
    private volatile CoreManifest manifest;
    private CoreBranch branch;
    private boolean startupCoreUpdated;

    @Override
    public void onLoad() {
        loadSaasConfig();
        Path runtime = getDataFolder().toPath().resolve("runtime");
        branch = new CoreBranch(saasConfig.getString("branch", saasConfig.getString("saas.branch", "main")));
        if (!branch.main()) runtime = runtime.resolve(branch.stem());
        coreJar = runtime.resolve(branch.stem() + ".jar");
        previousJar = runtime.resolve("floriumac-core.previous.jar");
        pendingJar = runtime.resolve("floriumac-core.pending.jar");

        try {
            Files.createDirectories(runtime);
            manifest = CoreManifest.fetch(branch);
        } catch (IOException failure) {
            getLogger().log(Level.SEVERE,
                    "Cannot initialize runtime or verify core against GitHub", failure);
            return;
        }
        // Startup uses the published core even when periodic updates are off.
        try {
            startupCoreUpdated = downloadIfChanged();
        } catch (Throwable failure) {
            getLogger().log(Level.WARNING,
                    "SaaS update check failed; trying the cached core", failure);
        }
        try {
            if (!Files.isRegularFile(coreJar)) {
                throw new IOException("No cached core JAR is available");
            }
            getLogger().info("Loading Florium core "
                    + sha256(coreJar).substring(0, 12));
            core = loadCore(coreJar);
            invoke(core, bootstrap -> bootstrap.loaded(this));
        } catch (Throwable failure) {
            startupCoreUpdated = false;
            CoreHandle failed = core;
            core = null;
            if (failed != null) {
                try {
                    invoke(failed, Bootstraper::disabled);
                } catch (Throwable cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                } finally {
                    close(failed);
                }
            }
            if (!restorePreviousCoreOnLoad(failure)) {
                getLogger().log(Level.SEVERE,
                        "Could not load the Florium core from SaaS or cache", failure);
            }
        }
    }

    @Override
    public void onEnable() {
        boolean updated = startupCoreUpdated;
        startupCoreUpdated = false;
        CoreHandle loaded = core;
        if (loaded == null) {
            getLogger().severe("Florium core is unavailable; disabling loader");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        try {
            invoke(loaded, bootstrap -> bootstrap.enabled(this));
        } catch (Throwable failure) {
            if (updated && Files.isRegularFile(previousJar)) {
                core = null;
                discardFailedCore(loaded, failure);
                getLogger().log(Level.SEVERE,
                        "Updated core failed to enable at startup; restoring the previous JAR", failure);
                restorePreviousCore();
                return;
            }
            getLogger().log(Level.SEVERE, "Could not enable Florium core", failure);
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        scheduleUpdater();
    }

    @Override
    public void onDisable() {
        stopUpdater();
        CoreHandle loaded = core;
        core = null;
        if (loaded == null) {
            return;
        }
        try {
            invoke(loaded, Bootstraper::disabled);
        } catch (Throwable failure) {
            getLogger().log(Level.WARNING,
                    "Could not cleanly disable Florium core", failure);
        } finally {
            close(loaded);
        }
    }

    private void checkForUpdate() {
        if (!isEnabled()) {
            return;
        }
        if (!updateRunning.compareAndSet(false, true)) {
            return;
        }
        try {
            if (!downloadIfChanged()) {
                updateRunning.set(false);
                return;
            }
            // Keep the guard held until the global-region activation finishes.
            if (legacyServer()) Bukkit.getScheduler().runTask(this, this::activateDownloadedCore);
            else Bukkit.getGlobalRegionScheduler().execute(this, this::activateDownloadedCore);
        } catch (Throwable failure) {
            updateRunning.set(false);
            getLogger().log(Level.WARNING,
                    "Could not check for a Florium update", failure);
        }
    }

    @Override
    public void requestUpdate(CommandSender sender, boolean install) {
        if (!sender.hasPermission("florium.admin")) {
            sender.sendMessage("§cУ вас нет права florium.admin.");
            return;
        }
        if (!isEnabled() || core == null) {
            sender.sendMessage("§cЯдро FloriumAC недоступно.");
            return;
        }
        if (!updateRunning.compareAndSet(false, true)) {
            sender.sendMessage("§eПроверка или обновление уже выполняется.");
            return;
        }
        sender.sendMessage(install ? "§eСкачивание обновления FloriumAC..." : "§eПроверка обновления FloriumAC...");
        try {
            Runnable work = () -> {
                boolean activating = false;
                try {
                    if (!install) {
                        boolean available = remoteUpdateAvailable();
                        reply(sender, available
                                ? "§aДоступно обновление ядра. Установить: /fac update"
                                : "§aУстановлена актуальная версия ядра FloriumAC.");
                    } else if (!downloadIfChanged()) {
                        reply(sender, "§aУстановлена актуальная версия ядра FloriumAC.");
                    } else {
                        runGlobal(() -> {
                            boolean activated = activateDownloadedCore();
                            reply(sender, activated ? "§aЯдро FloriumAC обновлено."
                                    : "§cОбновление не активировано. Состояние восстановления смотрите в консоли.");
                        });
                        activating = true;
                    }
                } catch (Throwable failure) {
                    getLogger().log(Level.WARNING, "Manual Florium update failed", failure);
                    reply(sender, "§cНе удалось проверить или установить обновление. Подробности в консоли.");
                } finally {
                    if (!activating) updateRunning.set(false);
                }
            };
            if (legacyServer()) Bukkit.getScheduler().runTaskAsynchronously(this, work);
            else Bukkit.getAsyncScheduler().runNow(this, ignored -> work.run());
        } catch (RuntimeException failure) {
            updateRunning.set(false);
            throw failure;
        }
    }

    private void runGlobal(Runnable action) {
        if (legacyServer()) Bukkit.getScheduler().runTask(this, action);
        else Bukkit.getGlobalRegionScheduler().execute(this, action);
    }

    private void reply(CommandSender sender, String message) {
        if (!isEnabled()) return;
        try {
            if (!legacyServer() && sender instanceof Player player) {
                player.getScheduler().run(this, ignored -> {
                    if (player.isOnline()) player.sendMessage(message);
                }, null);
            } else {
                runGlobal(() -> {
                    if (!(sender instanceof Player player) || player.isOnline()) sender.sendMessage(message);
                });
            }
        } catch (RuntimeException failure) {
            getLogger().log(Level.FINE, "Could not deliver update result", failure);
        }
    }

    private boolean remoteUpdateAvailable() throws Exception {
        UpdateSettings settings = updateSettings();
        String currentHash = Files.isRegularFile(coreJar) ? sha256(coreJar) : null;
        var response = CoreDownload.httpCheck(settings.uri(), settings.token(), currentHash,
                settings.connectTimeout(), settings.requestTimeout());
        if (!CoreDownload.updateAvailable(response, currentHash)) return false;
        if (branch.main()) CoreManifest.fetch(branch).requireCurrent(response.header("X-Florium-Sha256"));
        return true;
    }

    private boolean activateDownloadedCore() {
        try {
            CoreHandle old = core;
            if (old == null || !isEnabled()) {
                return false;
            }
            getLogger().info("A new Florium core was downloaded; reloading it");
            // Core shutdown cancels all plugin tasks, including the loader timer.
            stopUpdater();
            try {
                invoke(old, Bootstraper::disabled);
            } catch (Throwable failure) {
                getLogger().log(Level.WARNING,
                        "Old Florium core reported an error while stopping", failure);
            } finally {
                close(old);
                core = null;
            }

            CoreHandle replacement = null;
            try {
                promotePendingCore();
                replacement = loadCore(coreJar);
                invoke(replacement, bootstrap -> bootstrap.loaded(this));
                invoke(replacement, bootstrap -> bootstrap.enabled(this));
                core = replacement;
                getLogger().info("Florium core update activated successfully");
                scheduleUpdater();
                return true;
            } catch (Throwable failure) {
                if (replacement != null) {
                    try {
                        invoke(replacement, Bootstraper::disabled);
                    } catch (Throwable cleanupFailure) {
                        failure.addSuppressed(cleanupFailure);
                    }
                    close(replacement);
                }
                getLogger().log(Level.SEVERE,
                        "Updated core failed; restoring the previous JAR", failure);
                restorePreviousCore();
                return false;
            }
        } finally {
            updateRunning.set(false);
        }
    }

    private synchronized void stopUpdater() {
        Runnable updater = updateTask;
        updateTask = null;
        if (updater != null) updater.run();
    }

    private void restorePreviousCore() {
        if (!Files.isRegularFile(previousJar)) {
            getLogger().severe("Previous core JAR is unavailable; disabling loader");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        CoreHandle restored = null;
        try {
            verifyCached(previousJar);
            Files.copy(previousJar, coreJar,
                    StandardCopyOption.REPLACE_EXISTING);
            restored = loadCore(coreJar);
            invoke(restored, bootstrap -> bootstrap.loaded(this));
            invoke(restored, bootstrap -> bootstrap.enabled(this));
            core = restored;
            getLogger().warning("Previous Florium core restored successfully");
            scheduleUpdater();
        } catch (Throwable rollbackFailure) {
            if (restored != null) {
                discardFailedCore(restored, rollbackFailure);
            }
            getLogger().log(Level.SEVERE,
                    "Could not restore the previous Florium core", rollbackFailure);
            Bukkit.getPluginManager().disablePlugin(this);
        }
    }

    private boolean restorePreviousCoreOnLoad(Throwable originalFailure) {
        if (!Files.isRegularFile(previousJar)) {
            return false;
        }
        CoreHandle restored = null;
        try {
            verifyCached(previousJar);
            Files.copy(previousJar, coreJar,
                    StandardCopyOption.REPLACE_EXISTING);
            restored = loadCore(coreJar);
            invoke(restored, bootstrap -> bootstrap.loaded(this));
            core = restored;
            getLogger().warning(
                    "Previous Florium core restored after startup load failure");
            return true;
        } catch (Throwable rollbackFailure) {
            if (restored != null) {
                discardFailedCore(restored, rollbackFailure);
            }
            originalFailure.addSuppressed(rollbackFailure);
            return false;
        }
    }

    static {
        System.setProperty("java.net.preferIPv4Stack", "true");
    }

    private UpdateSettings updateSettings() {
        String baseUrl = saasConfig.getString("saas.url", "").trim();
        String token = saasConfig.getString("saas.api-key", "").trim();
        if (baseUrl.isBlank() || token.isBlank() || "change-me".equals(token)) {
            throw new IllegalStateException("saas.url and a real saas.api-key are required for updates");
        }
        int connectTimeout = Math.max(1000, saasConfig.getInt("saas.connect-timeout-ms", 5000));
        int requestTimeout = Math.max(1000, saasConfig.getInt("auto-update.download-timeout-ms", 30000));
        long maximum = Math.max(1L, saasConfig.getLong("auto-update.max-jar-size-mb", 64L)) * 1024L * 1024L;
        return new UpdateSettings(CoreDownload.updateUri(baseUrl, branch), token, connectTimeout, requestTimeout, maximum);
    }

    private record UpdateSettings(URI uri, String token, int connectTimeout, int requestTimeout, long maximum) {}

    private boolean downloadIfChanged() throws IOException {
        UpdateSettings settings = updateSettings();
        String currentHash = Files.isRegularFile(coreJar) ? sha256(coreJar) : null;
        var response = CoreDownload.httpDownload(settings.uri(), settings.token(), currentHash,
                settings.connectTimeout(), settings.requestTimeout(), settings.maximum(), getLogger()::info);
        if (response.statusCode() == 304) return false;
        if (response.statusCode() != 200) {
            throw new IOException("SaaS returned HTTP " + response.statusCode() + " for the core JAR");
        }

        Path temporary = coreJar.resolveSibling("Florium-core.download");
        Files.deleteIfExists(temporary);
        try {
            String hash = verifyDownload(response, temporary, settings.maximum());
            CoreManifest release = core == null ? manifest : CoreManifest.fetch(branch);
            if (branch.main()) release.requireCurrent(hash);
            installOrStage(temporary);
            manifest = release;
            getLogger().info("Florium core downloaded successfully: " + hash.substring(0, 12));
            return true;
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException failure) {
                getLogger().log(Level.WARNING, "Could not delete temporary core file: " + temporary, failure);
            }
        }
    }

    static String verifyDownload(CoreDownload.DownloadResponse response, Path temporary, long maximum) throws IOException {
        byte[] data = response.body();
        long length = CoreDownload.parseLongHeader(response.header("Content-Length"), data.length);
        if (length > maximum || length != data.length) {
            throw new IOException("Invalid core JAR size: declared=" + length + ", received=" + data.length);
        }
        String expected = response.header("X-Florium-Sha256");
        if (expected == null || !expected.trim().matches("(?i)[0-9a-f]{64}")) {
            throw new IOException("SaaS response has no valid core SHA-256");
        }
        if (data.length < 4 || data[0] != 'P' || data[1] != 'K' || data[2] != 3 || data[3] != 4) {
            throw new IOException("Downloaded file does not look like a JAR/ZIP");
        }

        Files.write(temporary, data);
        if (Files.size(temporary) != length) throw new IOException("Temporary file size mismatch");
        String actual = sha256(temporary);
        if (!actual.equalsIgnoreCase(expected.trim())) throw new IOException("Downloaded core JAR checksum mismatch");
        validateJar(temporary);
        return actual;
    }

    private void installOrStage(Path temporary) throws IOException {
        if (core != null) {
            replace(temporary, pendingJar);
            return;
        }
        if (Files.isRegularFile(coreJar)) {
            Files.copy(coreJar, previousJar, StandardCopyOption.REPLACE_EXISTING);
        }
        replace(temporary, coreJar);
    }

    private static void validateJar(Path path) throws IOException {
        try (JarFile jar = new JarFile(path.toFile(), true)) {
            if (jar.getEntry(CORE_ENTRY) == null) {
                throw new IOException("Downloaded JAR has no " + CORE_CLASS);
            }
        }
    }

    private void verifyCached(Path path) throws IOException {
        if (branch.main()) {
            String commit = manifest.requireTrusted(sha256(path));
            getLogger().info("Verified core: https://github.com/FloriumMC/florium-anticheat/commit/" + commit);
        } else {
            validateJar(path);
        }
    }

    private CoreHandle loadCore(Path path) throws Exception {
        verifyCached(path);
        CoreClassLoader classLoader = new CoreClassLoader(
                new java.net.URL[]{path.toUri().toURL()},
                getClass().getClassLoader());
        try {
            Class<?> type = Class.forName(CORE_CLASS, true, classLoader);
            Object instance = type.getDeclaredConstructor().newInstance();
            if (!(instance instanceof Bootstraper bootstrap)) {
                throw new IllegalStateException(
                        CORE_CLASS + " does not implement Bootstraper");
            }
            return new CoreHandle(classLoader, bootstrap);
        } catch (Throwable failure) {
            classLoader.close();
            throw failure;
        }
    }

    private void promotePendingCore() throws IOException {
        if (!Files.isRegularFile(pendingJar)) {
            throw new IOException("Downloaded core JAR is unavailable");
        }
        if (Files.isRegularFile(coreJar)) {
            Files.copy(coreJar, previousJar,
                    StandardCopyOption.REPLACE_EXISTING);
        }
        if (branch.main()) manifest.requireCurrent(sha256(pendingJar));
        else validateJar(pendingJar);
        replace(pendingJar, coreJar);
    }

    private static boolean legacyServer() {
        return Bukkit.getBukkitVersion().split("-")[0].equals("1.16.5");
    }

    private synchronized void scheduleUpdater() {
        long minutes = saasConfig.getLong(
                "auto-update.check-interval-minutes", 5L);
        if (!isEnabled()
                || !saasConfig.getBoolean("auto-update.enabled", true)
                || minutes <= 0L) {
            return;
        }
        if (updateTask != null) {
            return;
        }
        updateTask = null;
        long periodMinutes = Math.max(1L, minutes);
        if (legacyServer()) {
            org.bukkit.scheduler.BukkitTask task = Bukkit.getScheduler().runTaskTimerAsynchronously(
                    this, this::checkForUpdate, periodMinutes * 1200L, periodMinutes * 1200L);
            updateTask = task::cancel;
            return;
        }
        ScheduledTask task = Bukkit.getAsyncScheduler().runAtFixedRate(
                this,
                ignored -> checkForUpdate(),
                periodMinutes,
                periodMinutes,
                TimeUnit.MINUTES);
        updateTask = task::cancel;
    }

    private void loadSaasConfig() {
        if (!getDataFolder().isDirectory()
                && !getDataFolder().mkdirs()) {
            throw new IllegalStateException(
                    "Could not create the Florium data directory");
        }
        Path path = getDataFolder().toPath().resolve("saas.yml");
        boolean created = !Files.isRegularFile(path);
        if (created) {
            saveResource("saas.yml", false);
        }
        saasConfig = YamlConfiguration.loadConfiguration(path.toFile());
        if (created) {
            migrateLegacySaasConfig(path);
        }
    }

    private void migrateLegacySaasConfig(Path saasPath) {
        Path legacyPath = getDataFolder().toPath().resolve("config.yml");
        if (!Files.isRegularFile(legacyPath)) {
            return;
        }
        YamlConfiguration legacy = YamlConfiguration.loadConfiguration(
                legacyPath.toFile());
        boolean changed = false;
        for (String path : new String[]{
                "saas.enabled",
                "saas.url",
                "saas.api-key",
                "saas.connect-timeout-ms",
                "saas.request-timeout-ms",
                "saas.upload-timeout-ms",
                "auto-update.enabled",
                "auto-update.check-interval-minutes",
                "auto-update.download-timeout-ms",
                "auto-update.max-jar-size-mb"
        }) {
            if (legacy.contains(path)
                    && !legacy.isConfigurationSection(path)) {
                saasConfig.set(path, legacy.get(path));
                changed = true;
            }
        }
        if (!changed) {
            return;
        }
        try {
            saasConfig.save(saasPath.toFile());
            getLogger().info(
                    "Migrated SaaS connection settings to saas.yml");
        } catch (IOException failure) {
            throw new IllegalStateException(
                    "Could not save migrated saas.yml", failure);
        }
    }

    private static void invoke(CoreHandle handle, CoreAction action)
            throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(handle.classLoader());
        try {
            action.run(handle.bootstrap());
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private void close(CoreHandle handle) {
        try {
            handle.classLoader().close();
        } catch (IOException failure) {
            getLogger().log(Level.WARNING,
                    "Could not close the Florium core class loader", failure);
        }
    }

    private void discardFailedCore(CoreHandle handle, Throwable failure) {
        try {
            invoke(handle, Bootstraper::disabled);
        } catch (Throwable cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        } finally {
            close(handle);
        }
    }

    private static void replace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String sha256(Path path) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
        try (InputStream input = Files.newInputStream(path)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private record CoreHandle(
            URLClassLoader classLoader, Bootstraper bootstrap) {
    }

    @FunctionalInterface
    private interface CoreAction {
        void run(Bootstraper bootstrap) throws Exception;
    }
}

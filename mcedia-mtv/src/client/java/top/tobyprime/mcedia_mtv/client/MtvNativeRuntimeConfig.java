package top.tobyprime.mcedia_mtv.client;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.CustomValue;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.tobyprime.mcedia.runtime.NativeRuntime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Public configuration for MTV's on-demand native decoder runtime.
 *
 * <p>Host mods (or launch scripts through JVM properties) may register extra
 * download mirrors and pin the expected archive SHA-256 per platform. The
 * defaults come from this mod's own metadata so the runtime version always
 * matches the {@code mcedia_core_version} the jar was built against.
 *
 * <p>Checksums are never skipped: a pinned value is passed to
 * {@link NativeRuntime#configure(Path, String, List, String)}; without a pin the
 * runtime verifies against the published {@code SHA256SUMS-<platform>} file and
 * rejects the archive (fail-closed) if that file is missing or does not match.
 *
 * <ul>
 *     <li>{@value NativeRuntime#MIRRORS_PROPERTY}: extra comma separated sources,
 *     read by the runtime itself and tried first.</li>
 *     <li>{@value #VERSION_PROPERTY}: overrides the runtime archive version.</li>
 *     <li>{@value #SHA256_PROPERTY_PREFIX}{@code <platform>}: pins the SHA-256 of
 *     one platform archive, e.g. {@code -Dmcedia_mtv.native.sha256.macosx-arm64=...}.</li>
 * </ul>
 */
public final class MtvNativeRuntimeConfig {
    public static final String VERSION_PROPERTY = "mcedia_mtv.native.version";
    public static final String SHA256_PROPERTY_PREFIX = "mcedia_mtv.native.sha256.";

    private static final Logger LOGGER = LoggerFactory.getLogger(MtvNativeRuntimeConfig.class);
    private static final String MOD_ID = "mcedia_mtv";
    private static final String METADATA_KEY = "mcedia_mtv:native_runtime";
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Object LOCK = new Object();

    private static @Nullable String defaultVersion;
    private static @Nullable String defaultSource;
    private static @Nullable String versionOverride;
    private static final List<String> MIRRORS = new ArrayList<>();
    private static final Map<String, String> SHA256_BY_PLATFORM = new LinkedHashMap<>();
    private static boolean dirty = true;

    private MtvNativeRuntimeConfig() {
    }

    /**
     * Reads the defaults baked into {@code fabric.mod.json} at build time
     * (custom block {@value #METADATA_KEY}: {@code version}, {@code download_base}).
     */
    public static void loadDefaultsFromModMetadata() {
        FabricLoader.getInstance().getModContainer(MOD_ID).ifPresentOrElse(container -> {
            CustomValue custom = container.getMetadata().getCustomValue(METADATA_KEY);
            if (custom == null || custom.getType() != CustomValue.CvType.OBJECT) {
                LOGGER.warn("MTV mod metadata has no {} block; native runtime downloads stay unconfigured", METADATA_KEY);
                return;
            }
            var object = custom.getAsObject();
            setDefaults(stringValue(object.get("version")), stringValue(object.get("download_base")));
        }, () -> LOGGER.warn("MTV mod container {} not found; native runtime defaults unavailable", MOD_ID));
    }

    private static @Nullable String stringValue(@Nullable CustomValue value) {
        return value != null && value.getType() == CustomValue.CvType.STRING ? value.getAsString() : null;
    }

    /** Called by MTV itself with the values baked into its mod metadata at build time. */
    public static void setDefaults(@Nullable String version, @Nullable String primarySource) {
        synchronized (LOCK) {
            defaultVersion = blankToNull(version);
            defaultSource = blankToNull(primarySource);
            dirty = true;
        }
    }

    /** Overrides the runtime archive version (defaults to the bundled {@code mcedia_core_version}). */
    public static void setVersion(@Nullable String version) {
        synchronized (LOCK) {
            versionOverride = blankToNull(version);
            dirty = true;
        }
    }

    /**
     * Adds a download source tried before MTV's default release URL. The runtime
     * substitutes {@code {version}} and {@code {platform}} placeholders.
     */
    public static void registerMirror(String url) {
        String value = blankToNull(url);
        if (value == null) {
            throw new IllegalArgumentException("mirror URL must not be blank");
        }
        synchronized (LOCK) {
            if (!MIRRORS.contains(value)) {
                MIRRORS.add(value);
                dirty = true;
            }
        }
    }

    public static void registerMirrors(Collection<String> urls) {
        Objects.requireNonNull(urls, "urls").forEach(MtvNativeRuntimeConfig::registerMirror);
    }

    /** Pins the archive SHA-256 (64 hex characters) for one platform such as {@code macosx-arm64}. */
    public static void registerSha256(String platform, String sha256) {
        String key = normalizePlatform(platform);
        String value = normalizeSha256(sha256);
        synchronized (LOCK) {
            String previous = SHA256_BY_PLATFORM.put(key, value);
            if (!value.equals(previous)) {
                dirty = true;
            }
        }
    }

    public static void registerSha256(Map<String, String> sha256ByPlatform) {
        Objects.requireNonNull(sha256ByPlatform, "sha256ByPlatform").forEach(MtvNativeRuntimeConfig::registerSha256);
    }

    public static @Nullable String version() {
        String property = blankToNull(System.getProperty(VERSION_PROPERTY));
        if (property != null) {
            return property;
        }
        synchronized (LOCK) {
            return versionOverride != null ? versionOverride : defaultVersion;
        }
    }

    /** Registered mirrors first, then MTV's default release source. */
    public static List<String> downloadSources() {
        synchronized (LOCK) {
            var sources = new ArrayList<>(MIRRORS);
            if (defaultSource != null && !sources.contains(defaultSource)) {
                sources.add(defaultSource);
            }
            return List.copyOf(sources);
        }
    }

    /**
     * The pinned checksum for {@code platform}, or an empty string when none is
     * pinned (the runtime then requires the published checksum file).
     *
     * @throws IllegalStateException when a JVM property pin is malformed
     */
    public static String expectedSha256(String platform) {
        String key = normalizePlatform(platform);
        String property = blankToNull(System.getProperty(SHA256_PROPERTY_PREFIX + key));
        if (property != null) {
            if (!SHA256.matcher(property).matches()) {
                throw new IllegalStateException("malformed SHA-256 in -D" + SHA256_PROPERTY_PREFIX + key);
            }
            return property.toLowerCase(Locale.ROOT);
        }
        synchronized (LOCK) {
            return SHA256_BY_PLATFORM.getOrDefault(key, "");
        }
    }

    /** Applies the configuration to {@link NativeRuntime} when it changed since the last apply. */
    public static boolean applyIfNeeded(Path gameDirectory) {
        return applyIfNeeded(gameDirectory, NativeRuntime.platform(), NativeRuntime::configure);
    }

    static boolean applyIfNeeded(Path gameDirectory, String platform, Configurer configurer) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(configurer, "configurer");
        synchronized (LOCK) {
            if (!dirty) {
                return true;
            }
            String version = version();
            if (version == null) {
                LOGGER.error("MTV native runtime version is unknown; refusing to configure downloads");
                return false;
            }
            String sha256;
            try {
                sha256 = expectedSha256(platform);
            } catch (IllegalStateException e) {
                // Fail closed: an unusable pin must never degrade into "no pin".
                LOGGER.error("MTV native runtime checksum pin rejected: {}", e.getMessage());
                return false;
            }
            var sources = downloadSources();
            try {
                configurer.configure(gameDirectory, version, sources, sha256);
            } catch (IllegalStateException e) {
                LOGGER.warn("MTV native runtime configuration deferred: {}", e.getMessage());
                return false;
            }
            dirty = false;
            LOGGER.info("Configured MTV native runtime: version={}, platform={}, sources={}, pinnedSha256={}",
                    version, platform, sources.size(), !sha256.isEmpty());
            return true;
        }
    }

    /** Visible for tests. */
    static void resetForTesting() {
        synchronized (LOCK) {
            defaultVersion = null;
            defaultSource = null;
            versionOverride = null;
            MIRRORS.clear();
            SHA256_BY_PLATFORM.clear();
            dirty = true;
        }
    }

    private static String normalizePlatform(String platform) {
        String value = blankToNull(platform);
        if (value == null) {
            throw new IllegalArgumentException("platform must not be blank");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static String normalizeSha256(String sha256) {
        String value = blankToNull(sha256);
        if (value == null || !SHA256.matcher(value).matches()) {
            throw new IllegalArgumentException("SHA-256 must be 64 hexadecimal characters");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @FunctionalInterface
    interface Configurer {
        void configure(Path gameDirectory, String version, List<String> downloadSources, String sha256);
    }
}

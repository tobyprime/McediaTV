package top.tobyprime.mcedia_mtv.client;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MtvNativeRuntimeConfigTest {
    private static final String SHA = "ab".repeat(32);
    private static final Path GAME_DIR = Path.of("build", "test-game");

    private record Configured(Path gameDirectory, String version, List<String> sources, String sha256) {
    }

    private final List<Configured> calls = new ArrayList<>();
    private final MtvNativeRuntimeConfig.Configurer recorder =
            (gameDirectory, version, sources, sha256) -> calls.add(new Configured(gameDirectory, version, sources, sha256));

    @BeforeEach
    @AfterEach
    void reset() {
        MtvNativeRuntimeConfig.resetForTesting();
        System.clearProperty(MtvNativeRuntimeConfig.VERSION_PROPERTY);
        System.clearProperty(MtvNativeRuntimeConfig.SHA256_PROPERTY_PREFIX + "macosx-arm64");
    }

    @Test
    void defaultsComeFromModMetadataAndMirrorsAreTriedFirst() {
        MtvNativeRuntimeConfig.setDefaults("1.3.4", "https://github.com/tobyprime/McediaTV/releases/download/v1.4.9");
        MtvNativeRuntimeConfig.registerMirror("https://mirror.example/mcedia/{version}");
        MtvNativeRuntimeConfig.registerMirror("https://mirror.example/mcedia/{version}");

        assertTrue(MtvNativeRuntimeConfig.applyIfNeeded(GAME_DIR, "macosx-arm64", recorder));

        assertEquals(1, calls.size());
        var call = calls.getFirst();
        assertEquals("1.3.4", call.version());
        assertEquals(List.of("https://mirror.example/mcedia/{version}",
                "https://github.com/tobyprime/McediaTV/releases/download/v1.4.9"), call.sources());
        assertEquals("", call.sha256(), "no pin: runtime must verify against the published checksum file");
    }

    @Test
    void pinnedChecksumIsPassedForTheCurrentPlatformOnly() {
        MtvNativeRuntimeConfig.setDefaults("1.3.4", "https://example.test/base");
        MtvNativeRuntimeConfig.registerSha256(Map.of("MacOSX-ARM64", SHA.toUpperCase(), "linux-x86_64", "cd".repeat(32)));

        MtvNativeRuntimeConfig.applyIfNeeded(GAME_DIR, "macosx-arm64", recorder);

        assertEquals(SHA, calls.getFirst().sha256());
        assertEquals("cd".repeat(32), MtvNativeRuntimeConfig.expectedSha256("linux-x86_64"));
        assertEquals("", MtvNativeRuntimeConfig.expectedSha256("windows-x86_64"));
    }

    @Test
    void appliesOnlyAgainAfterAChange() {
        MtvNativeRuntimeConfig.setDefaults("1.3.4", "https://example.test/base");
        MtvNativeRuntimeConfig.applyIfNeeded(GAME_DIR, "macosx-arm64", recorder);
        MtvNativeRuntimeConfig.applyIfNeeded(GAME_DIR, "macosx-arm64", recorder);
        assertEquals(1, calls.size());

        MtvNativeRuntimeConfig.registerSha256("macosx-arm64", SHA);
        MtvNativeRuntimeConfig.applyIfNeeded(GAME_DIR, "macosx-arm64", recorder);
        assertEquals(2, calls.size());
        assertEquals(SHA, calls.getLast().sha256());
    }

    @Test
    void malformedChecksumsAreRejectedInsteadOfDisablingVerification() {
        assertThrows(IllegalArgumentException.class, () -> MtvNativeRuntimeConfig.registerSha256("macosx-arm64", "not-a-hash"));
        assertThrows(IllegalArgumentException.class, () -> MtvNativeRuntimeConfig.registerSha256("macosx-arm64", ""));

        MtvNativeRuntimeConfig.setDefaults("1.3.4", "https://example.test/base");
        System.setProperty(MtvNativeRuntimeConfig.SHA256_PROPERTY_PREFIX + "macosx-arm64", "1234");
        assertFalse(MtvNativeRuntimeConfig.applyIfNeeded(GAME_DIR, "macosx-arm64", recorder));
        assertTrue(calls.isEmpty(), "a bad pin must fail closed, never fall back to no pin");
    }

    @Test
    void jvmPropertiesOverrideVersionAndPin() {
        MtvNativeRuntimeConfig.setDefaults("1.3.4", "https://example.test/base");
        System.setProperty(MtvNativeRuntimeConfig.VERSION_PROPERTY, "1.3.5");
        System.setProperty(MtvNativeRuntimeConfig.SHA256_PROPERTY_PREFIX + "macosx-arm64", SHA);

        MtvNativeRuntimeConfig.applyIfNeeded(GAME_DIR, "macosx-arm64", recorder);

        assertEquals("1.3.5", calls.getFirst().version());
        assertEquals(SHA, calls.getFirst().sha256());
    }

    @Test
    void unknownVersionNeverConfigures() {
        assertFalse(MtvNativeRuntimeConfig.applyIfNeeded(GAME_DIR, "macosx-arm64", recorder));
        assertTrue(calls.isEmpty());
    }

    @Test
    void busyRuntimeDefersConfigurationUntilTheNextAttempt() {
        MtvNativeRuntimeConfig.setDefaults("1.3.4", "https://example.test/base");
        assertFalse(MtvNativeRuntimeConfig.applyIfNeeded(GAME_DIR, "macosx-arm64", (dir, version, sources, sha) -> {
            throw new IllegalStateException("native runtime download in progress");
        }));

        assertTrue(MtvNativeRuntimeConfig.applyIfNeeded(GAME_DIR, "macosx-arm64", recorder));
        assertEquals(1, calls.size());
    }
}

package top.tobyprime.mcedia_mtv.client.entityplayer;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.tobyprime.mcedia_mtv.client.MtvNativeRuntimePrompt;
import top.tobyprime.mcedia_mtv.client.channel.ClientChannelPlaybackManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tracks MTV host {@link Display.ItemDisplay} entities on the client.
 *
 * <p>Item displays are discovered through Fabric's entity load/unload events
 * (plus a low-frequency fallback scan) instead of walking every rendered entity
 * each tick, and each display's custom data is only re-parsed when its immutable
 * {@code CustomData} instance changes. With no MTV in range the per-tick cost is
 * a few reference comparisons, and the item renderer hook is a single
 * {@code isEmpty()} check.
 *
 * <p>All methods run on the client (render) thread.
 */
public final class EntityPlayerManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(EntityPlayerManager.class);
    private static final EntityPlayerManager INSTANCE = new EntityPlayerManager();
    /** Safety net for displays whose load event was missed (e.g. loaded before init). */
    private static final int FALLBACK_SCAN_INTERVAL_TICKS = 100;

    public static final String PLAYER_TAG = "mcedia_mtv";
    public static final String LEGACY_PLAYER_TAG = "mcedia_interaction_player";
    public static final String CONFIG_KEY = "mcedia_mtv";
    public static final String LEGACY_CONFIG_KEY = "mcedia_interaction_player";
    public static final String ENTITY_CONFIG_KEY = "entity_config";

    private final Map<Display.ItemDisplay, EntityPlayerHandle> activePlayers = new HashMap<>();
    /** Every known item display in the current level, tracked or not, with its config probe. */
    private final Map<Display.ItemDisplay, MtvHostConfigProbe> knownDisplays = new HashMap<>();
    private final List<Display.ItemDisplay> pendingRemoval = new ArrayList<>();
    private ClientLevel currentLevel;
    private int ticksSinceFallbackScan = FALLBACK_SCAN_INTERVAL_TICKS;
    private List<EntityPlayerHandle.WorldUiScreen> worldUiScreensCache = List.of();
    private boolean worldUiScreensDirty;

    private record ConfigProbe(boolean emptyItemStack, boolean missingCustomData, boolean missingConfigCompound) {
    }

    public static EntityPlayerManager getInstance() {
        return INSTANCE;
    }

    private EntityPlayerManager() {
    }

    public void onInitialize() {
        LOGGER.debug("EntityPlayerManager initialized");
        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);
        ClientEntityEvents.ENTITY_LOAD.register((entity, level) -> onEntityLoad(entity, level));
        ClientEntityEvents.ENTITY_UNLOAD.register((entity, level) -> onEntityUnload(entity));
        // Disconnect cleanup is ordered centrally (see MtvClientCleanup) so handles release
        // their channel references before sessions are cleared.
    }

    /** O(1); true when {@code display} hosts a tracked MTV player. */
    public boolean isTracked(Display.ItemDisplay display) {
        return !activePlayers.isEmpty() && activePlayers.containsKey(display);
    }

    public boolean hasActivePlayers() {
        return !activePlayers.isEmpty();
    }

    /** Render/input snapshot of all MTV screens; allocation-free while nothing changes. */
    public List<EntityPlayerHandle.WorldUiScreen> worldUiScreens() {
        if (activePlayers.isEmpty()) {
            return List.of();
        }
        if (worldUiScreensDirty) {
            var screens = new ArrayList<EntityPlayerHandle.WorldUiScreen>();
            for (var handle : activePlayers.values()) {
                screens.addAll(handle.worldUiScreens());
            }
            worldUiScreensCache = List.copyOf(screens);
            worldUiScreensDirty = false;
        }
        return worldUiScreensCache;
    }

    private void onEntityLoad(Entity entity, ClientLevel level) {
        if (entity instanceof Display.ItemDisplay display && level == currentLevel) {
            knownDisplays.putIfAbsent(display, new MtvHostConfigProbe());
        }
    }

    private void onEntityUnload(Entity entity) {
        if (entity instanceof Display.ItemDisplay display) {
            knownDisplays.remove(display);
        }
    }

    private void onClientTick(Minecraft client) {
        var level = client.level;
        if (level != currentLevel) {
            clearAll();
            knownDisplays.clear();
            currentLevel = level;
            ticksSinceFallbackScan = FALLBACK_SCAN_INTERVAL_TICKS;
            return;
        }
        if (level == null) return;

        if (++ticksSinceFallbackScan >= FALLBACK_SCAN_INTERVAL_TICKS) {
            ticksSinceFallbackScan = 0;
            fallbackScan(level);
        }
        discoverPlayers();
        ClientChannelPlaybackManager.getInstance().onClientTick(client);

        if (activePlayers.isEmpty()) {
            return;
        }
        var iterator = activePlayers.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var display = entry.getKey();
            var handle = entry.getValue();

            if (display.isRemoved()) {
                LOGGER.info("Destroy MTV handle because host display was removed: entityId={}, uuid={}, removalReason={}", display.getId(), display.getUUID(), display.getRemovalReason());
                handle.destroy("host display removed");
                iterator.remove();
                knownDisplays.remove(display);
                worldUiScreensDirty = true;
                continue;
            }

            var probe = knownDisplays.get(display);
            if (probe == null || !probe.test(display)) {
                var details = probeConfig(display);
                LOGGER.info(
                        "Destroy MTV handle because host display config is unavailable: entityId={}, uuid={}, emptyItemStack={}, missingCustomData={}, missingConfigCompound={}",
                        display.getId(),
                        display.getUUID(),
                        details.emptyItemStack(),
                        details.missingCustomData(),
                        details.missingConfigCompound()
                );
                handle.destroy("host display config unavailable");
                iterator.remove();
                worldUiScreensDirty = true;
                continue;
            }

            if (handle.tick()) {
                worldUiScreensDirty = true;
            }
        }
    }

    private void fallbackScan(ClientLevel level) {
        for (var entity : level.entitiesForRendering()) {
            if (entity instanceof Display.ItemDisplay display && !display.isRemoved()) {
                knownDisplays.putIfAbsent(display, new MtvHostConfigProbe());
            }
        }
    }

    private void discoverPlayers() {
        if (knownDisplays.isEmpty()) {
            return;
        }
        for (var entry : knownDisplays.entrySet()) {
            var display = entry.getKey();
            if (display.isRemoved()) {
                pendingRemoval.add(display);
                continue;
            }
            // Tracked displays are validated in the handle loop; check the cheap map first.
            if (activePlayers.containsKey(display) || !entry.getValue().test(display)) {
                continue;
            }
            LOGGER.info("Track MTV host display: entityId={}, uuid={}, pos={}", display.getId(), display.getUUID(), display.position());
            activePlayers.put(display, new EntityPlayerHandle(display));
            worldUiScreensDirty = true;
            MtvNativeRuntimePrompt.getInstance().onMediaEncountered();
        }
        if (!pendingRemoval.isEmpty()) {
            for (var display : pendingRemoval) {
                if (!activePlayers.containsKey(display)) {
                    knownDisplays.remove(display);
                }
            }
            pendingRemoval.clear();
        }
    }

    /** Diagnostic detail for the destroy log only; never on the hot path. */
    private static ConfigProbe probeConfig(Display.ItemDisplay display) {
        var itemStack = display.getItemStack();
        if (itemStack.isEmpty()) {
            return new ConfigProbe(true, true, true);
        }
        var customData = itemStack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        if (customData == null || customData.isEmpty()) {
            return new ConfigProbe(false, true, true);
        }
        return new ConfigProbe(false, false, !MtvHostConfigProbe.isMtvConfig(customData.copyTag()));
    }

    /**
     * Destroys every handle, giving back its channel references. Must run before
     * {@code ClientChannelPlaybackManager#clear()} on disconnect so detaches find
     * their sessions.
     */
    public void clearAll() {
        if (activePlayers.isEmpty()) {
            return;
        }
        for (var handle : activePlayers.values()) {
            handle.destroy("manager clearAll");
        }
        activePlayers.clear();
        worldUiScreensCache = List.of();
        worldUiScreensDirty = false;
        LOGGER.debug("Cleared all item display players");
    }

    /** Full reset for disconnect/server switch: handles plus the display registry. */
    public void reset() {
        clearAll();
        knownDisplays.clear();
        currentLevel = null;
        ticksSinceFallbackScan = FALLBACK_SCAN_INTERVAL_TICKS;
    }
}

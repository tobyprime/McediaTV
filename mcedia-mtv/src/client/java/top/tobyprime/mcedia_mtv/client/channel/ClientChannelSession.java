package top.tobyprime.mcedia_mtv.client.channel;

import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.tobyprime.mcedia.api.config.DecoderConfiguration;
import top.tobyprime.mcedia.api.player.MediaPlay;
import top.tobyprime.mcedia.api.resolver.MediaResolvers;
import top.tobyprime.mcedia.player.core.SingleMediaPlayer;
import top.tobyprime.mcedia_core.client.player.MediaPlayerHostManager;
import top.tobyprime.mcedia_core.client.player.PlayerHost;

public final class ClientChannelSession {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientChannelSession.class);
    private static final long PERIODIC_SYNC_THRESHOLD_US = 3_000_000L;
    private static final long FORCED_SYNC_THRESHOLD_US = 1_000_000L;
    private static final long HEARTBEAT_INTERVAL_MS = 5_000L;

    private final String channelId;
    private final PlayerHost host;
    private ClientChannelPlaybackSnapshot snapshot = ClientChannelPlaybackSnapshot.EMPTY;
    private String playingUrl;
    private double lastAppliedSpeed = Double.NaN;
    private int attachments;
    private long lastHeartbeatAtMs;
    private boolean loadingMedia;
    private boolean errorMedia;
    private boolean forceResyncRequested;
    private boolean lastDecoderSuspended;
    private long failedResolverStateRevision = -1L;
    /** Load completions are applied on the client thread only while their generation is current. */
    private final AsyncGeneration loads = new AsyncGeneration(runnable -> Minecraft.getInstance().execute(runnable));

    public ClientChannelSession(String channelId) {
        this.channelId = channelId;
        var handle = MediaPlayerHostManager.get().createHostAndGetId(new DecoderConfiguration.Builder().build());
        this.host = handle.host();
        LOGGER.info("Created MTV channel session: channel={}, hostId={}", channelId, handle.hostId());
    }

    public String getChannelId() {
        return channelId;
    }

    public ClientChannelPlaybackSnapshot getSnapshot() {
        return snapshot;
    }

    public PlayerHost getHost() {
        return host;
    }

    public void attach() {
        attachments++;
        LOGGER.debug("Attached MTV channel consumer: channel={}, attachments={}", channelId, attachments);
    }

    public void detach() {
        attachments = Math.max(0, attachments - 1);
        LOGGER.debug("Detached MTV channel consumer: channel={}, attachments={}", channelId, attachments);
    }

    public boolean isUnused() {
        return attachments == 0;
    }

    public void updateSnapshot(ClientChannelPlaybackSnapshot snapshot, boolean forceResync) {
        if (snapshot == null) {
            return;
        }
        if (this.snapshot.revision() != snapshot.revision()
                || !this.snapshot.mediaUrl().equals(snapshot.mediaUrl())
                || this.snapshot.paused() != snapshot.paused()
                || this.snapshot.audienceSuspended() != snapshot.audienceSuspended()
                || Double.compare(this.snapshot.speed(), snapshot.speed()) != 0) {
            forceResyncRequested = true;
        }
        forceResyncRequested = forceResyncRequested || forceResync;
        this.snapshot = snapshot;
    }

    public void tick() {
        if (attachments == 0) {
            stopMediaIfIdle();
            return;
        }
        long now = System.currentTimeMillis();
        if (!snapshot.hasMedia()) {
            stopMediaIfIdle();
            if (now - lastHeartbeatAtMs >= HEARTBEAT_INTERVAL_MS) {
                sendHeartbeat(snapshot, now);
            }
            return;
        }
        applySnapshot(snapshot);
        if (now - lastHeartbeatAtMs >= HEARTBEAT_INTERVAL_MS) {
            sendHeartbeat(snapshot, now);
        }
    }

    public void suspend() {
        loads.invalidate();
        snapshot = ClientChannelPlaybackSnapshot.EMPTY;
        playingUrl = null;
        loadingMedia = false;
        errorMedia = false;
        forceResyncRequested = false;
        lastDecoderSuspended = false;
        lastAppliedSpeed = Double.NaN;
        lastHeartbeatAtMs = 0L;
        failedResolverStateRevision = -1L;
        stopMedia();
    }

    public void destroy() {
        LOGGER.info("Destroying MTV channel session: channel={}, attachments={}, hasMedia={}",
                channelId, attachments, snapshot.hasMedia());
        suspend();
        loads.destroy();
        MtvHostGuard.requestDestroy(host);
    }

    public boolean isDestroyed() {
        return loads.isDestroyed();
    }

    private void stopMediaIfIdle() {
        if (playingUrl == null) {
            return;
        }
        LOGGER.debug("Stop MTV media because channel has no active snapshot: channel={}, playingUrl={}", channelId, playingUrl);
        loads.invalidate();
        playingUrl = null;
        loadingMedia = false;
        errorMedia = false;
        lastAppliedSpeed = Double.NaN;
        failedResolverStateRevision = -1L;
        stopMedia();
    }

    private void applySnapshot(ClientChannelPlaybackSnapshot snapshot) {
        if (!snapshot.hasMedia()) {
            stopMediaIfIdle();
            return;
        }
        boolean forceResync = forceResyncRequested;
        forceResyncRequested = false;
        boolean speedChanged = Double.compare(lastAppliedSpeed, snapshot.speed()) != 0;
        if (speedChanged) {
            lastAppliedSpeed = snapshot.speed();
        }
        boolean mediaChanged = !snapshot.mediaUrl().equals(playingUrl);
        long resolverStateRevision = MediaResolvers.getStateRevision();
        boolean localResolverStateChanged = errorMedia && failedResolverStateRevision >= 0L && resolverStateRevision != failedResolverStateRevision;
        boolean shouldRetryFailedMedia = errorMedia && !loadingMedia && (localResolverStateChanged || forceResync);
        if (mediaChanged || shouldRetryFailedMedia) {
            LOGGER.debug("Load MTV media from snapshot: channel={}, revision={}, mediaUrl={}, retry={}",
                    snapshot.channelId(), snapshot.revision(), snapshot.mediaUrl(), shouldRetryFailedMedia);
            playingUrl = snapshot.mediaUrl();
            loadingMedia = true;
            errorMedia = false;
            failedResolverStateRevision = -1L;
            loadMediaFromChannel(snapshot);
            return;
        }

        var player = host.getPlayer();
        if (!(player instanceof SingleMediaPlayer singlePlayer)) {
            return;
        }

        long target = computeTargetPositionUs(snapshot);
        long localPos = singlePlayer.getMedia() == null ? -1L : singlePlayer.getMedia().getEstimatedTime();
        long deltaUs = localPos >= 0 ? Math.abs(target - localPos) : Long.MAX_VALUE;
        boolean stateMismatch = snapshot.paused() != singlePlayer.isPaused();
        boolean shouldSeek = localPos >= 0 && ((forceResync && deltaUs > FORCED_SYNC_THRESHOLD_US) || deltaUs > PERIODIC_SYNC_THRESHOLD_US || stateMismatch);
        if (shouldSeek) {
            singlePlayer.seekAsync(target);
        }
        if (stateMismatch) {
            singlePlayer.setPaused(snapshot.paused());
        }
        if (speedChanged) {
            singlePlayer.setSpeed(snapshot.speed());
        }
    }

    private void loadMediaFromChannel(ClientChannelPlaybackSnapshot snapshot) {
        var player = host.getPlayer();
        if (!(player instanceof SingleMediaPlayer singlePlayer)) {
            LOGGER.warn("Host player is not SingleMediaPlayer for channel={}", snapshot.channelId());
            return;
        }
        long resolverStateRevision = MediaResolvers.getStateRevision();
        long generation = loads.next();
        try {
            // Completions arrive on decoder/resolver threads; AsyncGeneration hops them back to
            // the client thread and drops them if a newer load, a stop or destroy superseded them.
            singlePlayer.playAsync(() -> MediaResolvers.resolve(snapshot.mediaUrl()))
                    .whenComplete(loads.deliver(generation, (mediaPlay, throwable) -> {
                        if (throwable == null && mediaPlay != null) {
                            onMediaLoaded(singlePlayer, snapshot, mediaPlay);
                        } else {
                            onMediaLoadFailed(snapshot, resolverStateRevision, throwable);
                        }
                    }));
        } catch (Exception e) {
            onMediaLoadFailed(snapshot, resolverStateRevision, e);
        }
    }

    private void onMediaLoaded(SingleMediaPlayer singlePlayer, ClientChannelPlaybackSnapshot loadedSnapshot, MediaPlay mediaPlay) {
        loadingMedia = false;
        errorMedia = false;
        failedResolverStateRevision = -1L;
        // Seek against the newest snapshot: the server may have moved on while resolving.
        var latest = snapshot.mediaUrl().equals(loadedSnapshot.mediaUrl()) ? snapshot : loadedSnapshot;
        long target = computeTargetPositionUs(latest);
        var duration = mediaPlay.getDuration();
        long seekTarget = duration > 0 ? Math.min(target, duration) : target;
        singlePlayer.seekAsync(seekTarget);
        singlePlayer.setSpeed(latest.speed());
        singlePlayer.setPaused(latest.paused());
        sendHeartbeat(latest, System.currentTimeMillis());
    }

    private void onMediaLoadFailed(ClientChannelPlaybackSnapshot failedSnapshot, long resolverStateRevision, Throwable throwable) {
        loadingMedia = false;
        errorMedia = true;
        failedResolverStateRevision = resolverStateRevision;
        LOGGER.error("Failed to load media from channel: {}", failedSnapshot.mediaUrl(), throwable);
        sendHeartbeat(failedSnapshot, System.currentTimeMillis());
    }

    private long computeTargetPositionUs(ClientChannelPlaybackSnapshot snapshot) {
        long target = snapshot.anchorMediaTimeUs();
        if (!snapshot.paused()) {
            target += (long) (Math.max(0L, snapshot.elapsedTimeMs()) * 1000L * snapshot.speed());
            target += (long) (Math.max(0L, currentMonotonicMs() - snapshot.receivedAtMonotonicMs()) * 1000L * snapshot.speed());
        }
        if (snapshot.resolvedDurationUs() > 0L) {
            target = Math.min(target, snapshot.resolvedDurationUs());
        }
        return Math.max(0L, target);
    }

    private void sendHeartbeat(ClientChannelPlaybackSnapshot snapshot, long nowMs) {
        reportPlayback(snapshot);
        lastHeartbeatAtMs = nowMs;
    }

    private void reportPlayback(ClientChannelPlaybackSnapshot snapshot) {
        var player = host.getPlayer();
        if (!(player instanceof SingleMediaPlayer singlePlayer)) {
            return;
        }
        var mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        var media = singlePlayer.getMedia();
        long resolvedDurationUs = 0L;
        boolean suspended = host.isDecoderSuspended();
        if (lastDecoderSuspended && !suspended) {
            forceResyncRequested = true;
        }
        lastDecoderSuspended = suspended;
        boolean loaded = false;
        boolean completed = false;
        if (media != null) {
            long localPositionUs = Math.max(0L, media.getEstimatedTime());
            resolvedDurationUs = Math.max(0L, media.getDuration());
            loaded = !suspended;
            completed = loaded && resolvedDurationUs > 0L && localPositionUs >= resolvedDurationUs;
        }
        MtvChannelHeartbeatSender.send(new MtvAudienceHeartbeat(
                resolveHeartbeatChannelId(snapshot),
                resolveHeartbeatRevision(snapshot),
                loaded,
                completed,
                resolvedDurationUs,
                errorMedia,
                suspended
        ));
    }

    private String resolveHeartbeatChannelId(ClientChannelPlaybackSnapshot snapshot) {
        return snapshot.channelId() == null || snapshot.channelId().isBlank() ? channelId : snapshot.channelId();
    }

    private long resolveHeartbeatRevision(ClientChannelPlaybackSnapshot snapshot) {
        return resolveHeartbeatChannelId(snapshot).equals(snapshot.channelId()) ? snapshot.revision() : 0L;
    }

    private void stopMedia() {
        var player = host.getPlayer();
        if (player instanceof SingleMediaPlayer singlePlayer) {
            singlePlayer.close();
        }
    }

    static long currentMonotonicMs() {
        return System.nanoTime() / 1_000_000L;
    }
}

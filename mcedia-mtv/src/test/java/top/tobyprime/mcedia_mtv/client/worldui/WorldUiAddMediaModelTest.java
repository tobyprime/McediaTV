package top.tobyprime.mcedia_mtv.client.worldui;

import org.junit.jupiter.api.Test;
import top.tobyprime.mcedia.api.media.MediaCollection;
import top.tobyprime.mcedia.api.media.MediaCollectionItem;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiControlArgument;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiControlRequest;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiControlError;
import top.tobyprime.mcedia_mtv.client.channel.worldui.WorldUiControlResult;
import top.tobyprime.mcedia_mtv.client.metadata.MtvMediaMetadata;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldUiAddMediaModelTest {
    @Test
    void closingCancelsThePendingDebouncedResolution() {
        var cancelled = new AtomicInteger();
        var scheduled = new ArrayList<Runnable>();
        var resolves = new AtomicInteger();
        var model = new WorldUiAddMediaModel(url -> {
            resolves.incrementAndGet();
            return new CompletableFuture<>();
        }, url -> CompletableFuture.completedFuture(Optional.empty()), task -> {
            scheduled.add(task);
            return cancelled::incrementAndGet;
        });

        model.setInput("https://example.com/video");
        model.close();

        assertEquals(1, cancelled.get());
        scheduled.forEach(Runnable::run);
        assertEquals(0, resolves.get(), "a closed screen must not start resolving");
        model.setInput("https://example.com/other");
        assertEquals(1, scheduled.size(), "input after close is ignored");
    }

    @Test
    void lateResolverCallbackAfterCloseIsIgnored() {
        var resolver = new CompletableFuture<MtvMediaMetadata>();
        var model = new WorldUiAddMediaModel(url -> resolver,
                url -> CompletableFuture.completedFuture(Optional.empty()),
                task -> {
                    task.run();
                    return WorldUiAddMediaModel.Cancellable.NONE;
                });
        model.setInput("https://example.com/video");

        model.close();
        resolver.complete(new MtvMediaMetadata("https://example.com/video", "title", "", "", "", "", MtvMediaMetadata.Status.RESOLVED, ""));

        assertTrue(model.isClosed());
        assertFalse(model.canConfirm());
        assertEquals(null, model.preview());
    }

    @Test
    void confirmIsDisabledUntilTheLocalResolverReturnsSupportedMetadata() {
        var resolver = new CompletableFuture<MtvMediaMetadata>();
        var model = new WorldUiAddMediaModel(url -> resolver);

        model.setInput("https://unsupported.example/video");
        assertFalse(model.canConfirm());
        resolver.complete(MtvMediaMetadata.failed("https://unsupported.example/video", "unsupported"));

        assertFalse(model.canConfirm());
    }

    @Test
    void confirmSendsOnlyResolvedUrlForSelectedAddMode() {
        var sender = new RecordingSender();
        var metadata = new MtvMediaMetadata("https://example.com/video", "title", "", "", "", "", MtvMediaMetadata.Status.RESOLVED, "");
        var model = new WorldUiAddMediaModel(url -> CompletableFuture.completedFuture(metadata));
        model.setInput("https://example.com/video");

        assertTrue(model.canConfirm());
        assertTrue(model.confirm(new WorldUiInteractionState.Target(UUID.randomUUID(), "screen_0", "self:test", 4L), sender, WorldUiAddMediaModel.AddMode.INSERT_NEXT));
        assertFalse(model.canConfirm());
        assertEquals(1, sender.requests.size());
        assertEquals("INSERT_NEXT", sender.requests.getFirst().operation().name());
        assertEquals("https://example.com/video", ((WorldUiControlArgument.MediaUrl) sender.requests.getFirst().argument()).value());
    }

    @Test
    void closesOnlyAfterTheMatchingAddRequestIsAccepted() {
        var sender = new RecordingSender();
        var metadata = new MtvMediaMetadata("https://example.com/video", "title", "", "", "", "", MtvMediaMetadata.Status.RESOLVED, "");
        var model = new WorldUiAddMediaModel(url -> CompletableFuture.completedFuture(metadata));
        model.setInput("https://example.com/video");
        model.confirm(new WorldUiInteractionState.Target(UUID.randomUUID(), "screen_0", "self:test", 4L), sender, WorldUiAddMediaModel.AddMode.APPEND);
        long requestId = sender.requests.getFirst().requestId();

        model.onControlResult(new WorldUiControlResult(requestId, false, WorldUiControlError.STALE_REVISION, 5L));
        assertFalse(model.consumeAccepted());
        assertTrue(model.canConfirm());
        model.confirm(new WorldUiInteractionState.Target(UUID.randomUUID(), "screen_0", "self:test", 5L), sender, WorldUiAddMediaModel.AddMode.APPEND);
        long secondRequestId = sender.requests.getLast().requestId();
        model.onControlResult(new WorldUiControlResult(secondRequestId, true, WorldUiControlError.NONE, 5L));
        assertTrue(model.consumeAccepted());
        assertFalse(model.consumeAccepted());
    }

    @Test
    void rejectedAddKeepsPreviewAndExposesTheStableErrorCode() {
        var sender = new RecordingSender();
        var metadata = new MtvMediaMetadata("https://example.com/video", "title", "", "", "", "", MtvMediaMetadata.Status.RESOLVED, "");
        var model = new WorldUiAddMediaModel(url -> CompletableFuture.completedFuture(metadata));
        model.setInput("https://example.com/video");
        model.confirm(new WorldUiInteractionState.Target(UUID.randomUUID(), "screen_0", "self:test", 4L), sender, WorldUiAddMediaModel.AddMode.APPEND);

        model.onControlResult(new WorldUiControlResult(sender.requests.getFirst().requestId(), false, WorldUiControlError.PERMISSION_DENIED, 4L));

        assertEquals(WorldUiControlError.PERMISSION_DENIED, model.lastError());
        assertEquals(metadata, model.preview());
        assertFalse(model.consumeAccepted());
    }

    @Test
    void rapidInputOnlyResolvesTheLatestUrlAfterDebounce() {
        var scheduler = new RecordingScheduler();
        var resolveCount = new AtomicInteger();
        var model = new WorldUiAddMediaModel(url -> {
            resolveCount.incrementAndGet();
            return CompletableFuture.completedFuture(new MtvMediaMetadata(url, "title", "", "", "", "", MtvMediaMetadata.Status.RESOLVED, ""));
        }, scheduler);

        model.setInput("https://example.test/first");
        model.setInput("https://example.test/final");
        scheduler.runScheduled();

        assertEquals(1, resolveCount.get());
        assertEquals("https://example.test/final", model.preview().normalizedUrl());
    }

    @Test
    void collectionDetectionEnablesAddCollectionConfirm() {
        var collectionFuture = new CompletableFuture<Optional<MediaCollection>>();
        var model = new WorldUiAddMediaModel(
                url -> CompletableFuture.completedFuture(MtvMediaMetadata.failed(url, "collection not a single media")),
                url -> collectionFuture,
                task -> { task.run(); return WorldUiAddMediaModel.Cancellable.NONE; });

        model.setInput("https://www.bilibili.com/bangumi/play/ss47561");
        assertFalse(model.canConfirmCollection());
        collectionFuture.complete(Optional.of(new TestCollection("season", List.of(new TestCollectionItem("ep1", "https://www.bilibili.com/bangumi/play/ep1")))));

        assertTrue(model.canConfirmCollection());
        assertTrue(model.collection() != null);
    }

    @Test
    void confirmCollectionSendsAddCollectionWithAllItemTargets() {
        var sender = new RecordingSender();
        var model = new WorldUiAddMediaModel(
                url -> CompletableFuture.completedFuture(MtvMediaMetadata.failed(url, "collection not a single media")),
                url -> CompletableFuture.completedFuture(Optional.of(new TestCollection("season", List.of(
                        new TestCollectionItem("ep1", "https://www.bilibili.com/bangumi/play/ep1"),
                        new TestCollectionItem("ep2", "https://www.bilibili.com/bangumi/play/ep2"))))),
                task -> { task.run(); return WorldUiAddMediaModel.Cancellable.NONE; });
        model.setInput("https://www.bilibili.com/bangumi/play/ss47561");

        assertTrue(model.confirmCollection(new WorldUiInteractionState.Target(UUID.randomUUID(), "screen_0", "self:test", 4L), sender));
        assertFalse(model.canConfirmCollection());
        assertEquals(1, sender.requests.size());
        assertEquals("ADD_COLLECTION", sender.requests.getFirst().operation().name());
        var argument = (WorldUiControlArgument.MediaUrlList) sender.requests.getFirst().argument();
        assertEquals(List.of("https://www.bilibili.com/bangumi/play/ep1", "https://www.bilibili.com/bangumi/play/ep2"), argument.urls());
    }

    @Test
    void confirmCollectionTruncatesToTheProtocolCap() {
        var sender = new RecordingSender();
        var manyItems = new ArrayList<MediaCollectionItem>();
        for (int i = 0; i < 250; i++) {
            manyItems.add(new TestCollectionItem("ep" + i, "https://www.bilibili.com/bangumi/play/ep" + i));
        }
        var model = new WorldUiAddMediaModel(
                url -> CompletableFuture.completedFuture(MtvMediaMetadata.failed(url, "collection not a single media")),
                url -> CompletableFuture.completedFuture(Optional.of(new TestCollection("season", manyItems))),
                task -> { task.run(); return WorldUiAddMediaModel.Cancellable.NONE; });
        model.setInput("https://www.bilibili.com/bangumi/play/ss47561");

        assertTrue(model.confirmCollection(new WorldUiInteractionState.Target(UUID.randomUUID(), "screen_0", "self:test", 4L), sender));
        var argument = (WorldUiControlArgument.MediaUrlList) sender.requests.getFirst().argument();
        assertEquals(200, argument.urls().size());
        assertEquals("https://www.bilibili.com/bangumi/play/ep0", argument.urls().getFirst());
        assertEquals("https://www.bilibili.com/bangumi/play/ep199", argument.urls().getLast());
    }

    private static final class TestCollection implements MediaCollection {
        private final String title;
        private final List<MediaCollectionItem> items;

        private TestCollection(String title, List<MediaCollectionItem> items) {
            this.title = title;
            this.items = items;
        }

        @Override public String getTitle() { return title; }
        @Override public String getCoverUrl() { return null; }
        @Override public List<MediaCollectionItem> getItems() { return items; }
    }

    private static final class TestCollectionItem implements MediaCollectionItem {
        private final String title;
        private final String resolutionTarget;

        private TestCollectionItem(String title, String resolutionTarget) {
            this.title = title;
            this.resolutionTarget = resolutionTarget;
        }

        @Override public String getTitle() { return title; }
        @Override public String getCoverUrl() { return null; }
        @Override public String getResolutionTarget() { return resolutionTarget; }
    }

    private static final class RecordingSender implements WorldUiInteractionState.ControlSender {
        private final List<WorldUiControlRequest> requests = new ArrayList<>();

        @Override
        public void send(WorldUiControlRequest request) {
            requests.add(request);
        }

        @Override
        public void watch(WorldUiInteractionState.Target target) {
        }

        @Override
        public void unwatch(WorldUiInteractionState.Target target) {
        }
    }

    private static final class RecordingScheduler implements WorldUiAddMediaModel.ResolutionScheduler {
        private Runnable task;

        @Override
        public WorldUiAddMediaModel.Cancellable schedule(Runnable next) {
            task = next;
            return () -> task = null;
        }

        void runScheduled() {
            Runnable next = task;
            task = null;
            if (next != null) next.run();
        }
    }
}

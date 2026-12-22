package top.tobyprime.mcedia_mtv.client;

import org.junit.jupiter.api.Test;
import top.tobyprime.mcedia.runtime.NativeRuntime;
import top.tobyprime.mcedia.runtime.NativeRuntime.State;
import top.tobyprime.mcedia.runtime.NativeRuntime.Status;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MtvNativeRuntimeScreenModelTest {
    private static final class QueueExecutor implements Executor {
        final ArrayDeque<Runnable> queue = new ArrayDeque<>();

        @Override
        public void execute(Runnable command) {
            queue.add(command);
        }

        void drain() {
            while (!queue.isEmpty()) queue.poll().run();
        }
    }

    private static final class FakeRuntime implements MtvNativeRuntimeScreenModel.RuntimeView {
        final List<Consumer<Status>> listeners = new ArrayList<>();
        Status status = MtvNativeRuntimeScreenModelTest.status(State.MISSING, 0, -1, null);
        CompletableFuture<State> download = new CompletableFuture<>();
        int downloads;

        @Override
        public void addListener(Consumer<Status> listener) {
            listeners.add(listener);
        }

        @Override
        public void removeListener(Consumer<Status> listener) {
            listeners.remove(listener);
        }

        @Override
        public Status status() {
            return status;
        }

        @Override
        public CompletableFuture<State> downloadAsync() {
            downloads++;
            return download;
        }

        @Override
        public String platform() {
            return "macosx-arm64";
        }

        void publish(Status next) {
            status = next;
            List.copyOf(listeners).forEach(listener -> listener.accept(next));
        }
    }

    private static Status status(State state, long downloaded, long total, String error) {
        return new Status(state, "macosx-arm64", downloaded, total, null, error);
    }

    @Test
    void listenerUpdatesAreAppliedOnTheClientThreadOnly() {
        var client = new QueueExecutor();
        var runtime = new FakeRuntime();
        var model = new MtvNativeRuntimeScreenModel(client, runtime);
        model.open();

        runtime.publish(status(State.DOWNLOADING, 50, 200, null));
        assertEquals(State.MISSING, model.status().state(), "download thread must not mutate UI state");

        client.drain();
        assertEquals(State.DOWNLOADING, model.status().state());
        assertEquals(MtvNativeRuntimeScreenModel.KEY_DOWNLOADING, model.statusLine().key());
        assertArrayEquals(new Object[] {25}, model.statusLine().args());
    }

    @Test
    void reopeningOnResizeDoesNotDuplicateListenersAndCloseUnregisters() {
        var runtime = new FakeRuntime();
        var model = new MtvNativeRuntimeScreenModel(Runnable::run, runtime);
        model.open();
        model.open();
        assertEquals(1, runtime.listeners.size());

        model.close();
        assertTrue(runtime.listeners.isEmpty());
        runtime.publish(status(State.FAILED, 0, -1, "late"));
        assertEquals(State.MISSING, model.status().state(), "a closed screen ignores late updates");
    }

    @Test
    void downloadIsOfferedOnlyWhenItCanHelp() {
        var runtime = new FakeRuntime();
        var model = new MtvNativeRuntimeScreenModel(Runnable::run, runtime);
        model.open();
        assertTrue(model.canDownload());

        model.startDownload();
        runtime.publish(status(State.DOWNLOADING, 0, -1, null));
        assertFalse(model.canDownload());
        model.startDownload();
        assertEquals(1, runtime.downloads);

        runtime.status = MtvNativeRuntimeScreenModelTest.status(State.FAILED, 0, -1, "SHA-256 mismatch");
        runtime.download.complete(State.FAILED);
        assertTrue(model.canDownload(), "a failed download can be retried");
        assertEquals(MtvNativeRuntimeScreenModel.KEY_FAILED, model.statusLine().key());
        assertArrayEquals(new Object[] {"SHA-256 mismatch"}, model.statusLine().args());
    }

    @Test
    void describesEveryStateWithTheFinalCopyKeys() {
        assertEquals(MtvNativeRuntimeScreenModel.KEY_READY, MtvNativeRuntimeScreenModel.describe(null).key());
        assertEquals(MtvNativeRuntimeScreenModel.KEY_READY, MtvNativeRuntimeScreenModel.describe(status(State.MISSING, 0, -1, null)).key());
        assertArrayEquals(new Object[] {0}, MtvNativeRuntimeScreenModel.describe(status(State.DOWNLOADING, 10, -1, null)).args());
        assertArrayEquals(new Object[] {100}, MtvNativeRuntimeScreenModel.describe(status(State.DOWNLOADING, 300, 300, null)).args());
        assertEquals(MtvNativeRuntimeScreenModel.KEY_VERIFYING, MtvNativeRuntimeScreenModel.describe(status(State.VERIFYING, 0, -1, null)).key());
        assertEquals(MtvNativeRuntimeScreenModel.KEY_SUCCESS, MtvNativeRuntimeScreenModel.describe(status(State.READY, 0, -1, null)).key());
        assertEquals(MtvNativeRuntimeScreenModel.KEY_SUCCESS, MtvNativeRuntimeScreenModel.describe(status(State.BUILTIN, 0, -1, null)).key());
        assertEquals(MtvNativeRuntimeScreenModel.KEY_FAILED, MtvNativeRuntimeScreenModel.describe(status(State.UNSUPPORTED, 0, -1, null)).key());
        assertArrayEquals(new Object[] {"unknown error"}, MtvNativeRuntimeScreenModel.describe(status(State.FAILED, 0, -1, " ")).args());
    }

    @Test
    void formatsPercentTemplatesThatVanillaTranslationCannot() {
        var lang = Map.of(
                MtvNativeRuntimeScreenModel.KEY_DOWNLOADING, "正在下载解码库... %d%%",
                MtvNativeRuntimeScreenModel.KEY_FAILED, "下载或校验失败：%s");

        assertEquals("正在下载解码库... 42%", MtvNativeRuntimeScreenModel.format(
                new MtvNativeRuntimeScreenModel.Line(MtvNativeRuntimeScreenModel.KEY_DOWNLOADING, 42), lang::get));
        assertEquals("下载或校验失败：timeout", MtvNativeRuntimeScreenModel.format(
                new MtvNativeRuntimeScreenModel.Line(MtvNativeRuntimeScreenModel.KEY_FAILED, "timeout"), lang::get));
        assertEquals("broken %d", MtvNativeRuntimeScreenModel.format(
                new MtvNativeRuntimeScreenModel.Line("x", "not-a-number"), key -> "broken %d"));
    }

    @Test
    void platformFallsBackToTheRuntimeWhenUnknown() {
        var runtime = new FakeRuntime();
        var model = new MtvNativeRuntimeScreenModel(Runnable::run, runtime);
        assertSame("macosx-arm64", model.platform());
        assertFalse(model.finished());
        model.open();
        runtime.publish(new NativeRuntime.Status(State.READY, "linux-x86_64", 0, -1, null, null));
        assertEquals("linux-x86_64", model.platform());
        assertTrue(model.finished());
    }
}

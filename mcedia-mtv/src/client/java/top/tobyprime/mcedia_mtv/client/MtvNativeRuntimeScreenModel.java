package top.tobyprime.mcedia_mtv.client;

import net.minecraft.locale.Language;
import org.jspecify.annotations.Nullable;
import top.tobyprime.mcedia.runtime.NativeRuntime;

import java.util.IllegalFormatException;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Version-independent state behind every {@code MtvNativeRuntimeScreen}.
 *
 * <p>{@link NativeRuntime} publishes status changes on its download thread, so
 * every update is marshalled to the client thread through {@code mainThread}
 * before it becomes visible; the published field is {@code volatile} so the
 * render thread always reads a complete snapshot. {@link #close()} must be
 * called from {@code Screen#removed()} to unregister the listener.
 */
public final class MtvNativeRuntimeScreenModel {
    public static final String KEY_READY = "mcedia_mtv.native_runtime.ready";
    public static final String KEY_DOWNLOADING = "mcedia_mtv.native_runtime.downloading";
    public static final String KEY_VERIFYING = "mcedia_mtv.native_runtime.verifying";
    public static final String KEY_SUCCESS = "mcedia_mtv.native_runtime.success";
    public static final String KEY_FAILED = "mcedia_mtv.native_runtime.failed";

    private final Executor mainThread;
    private final RuntimeView runtime;
    private final Consumer<NativeRuntime.Status> listener = this::onStatus;
    private volatile NativeRuntime.@Nullable Status status;
    private volatile boolean closed = true;

    public MtvNativeRuntimeScreenModel(Executor mainThread) {
        this(mainThread, RuntimeView.NATIVE);
    }

    MtvNativeRuntimeScreenModel(Executor mainThread, RuntimeView runtime) {
        this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    /** Idempotent: {@code Screen#init()} runs again on every resize. */
    public void open() {
        if (closed) {
            closed = false;
            runtime.addListener(listener);
        }
        status = runtime.status();
    }

    public void close() {
        if (!closed) {
            closed = true;
            runtime.removeListener(listener);
        }
    }

    public void startDownload() {
        if (!canDownload()) {
            return;
        }
        runtime.downloadAsync().whenComplete((state, error) -> publishLatest());
    }

    public boolean canDownload() {
        var current = status;
        if (current == null) {
            return false;
        }
        return current.state() == NativeRuntime.State.MISSING || current.state() == NativeRuntime.State.FAILED;
    }

    public boolean finished() {
        var current = status;
        return current != null && (current.state() == NativeRuntime.State.READY || current.state() == NativeRuntime.State.BUILTIN);
    }

    public String platform() {
        var current = status;
        return current == null || current.platform() == null ? runtime.platform() : current.platform();
    }

    public NativeRuntime.@Nullable Status status() {
        return status;
    }

    /** Translation key plus arguments describing the current state. */
    public Line statusLine() {
        return describe(status);
    }

    /**
     * Localized status text. Formatted with {@link String#format} rather than
     * {@code Component.translatable} because the progress line uses {@code %d%%},
     * which vanilla translation templates (only {@code %s}) reject.
     */
    public String statusText() {
        return format(statusLine(), key -> Language.getInstance().getOrDefault(key));
    }

    static String format(Line line, Function<String, String> lookup) {
        String template = lookup.apply(line.key());
        if (template == null) {
            template = line.key();
        }
        if (line.args().length == 0) {
            return template;
        }
        try {
            return String.format(Locale.ROOT, template, line.args());
        } catch (IllegalFormatException e) {
            return template;
        }
    }

    static Line describe(NativeRuntime.@Nullable Status status) {
        if (status == null) {
            return new Line(KEY_READY);
        }
        return switch (status.state()) {
            case MISSING -> new Line(KEY_READY);
            case DOWNLOADING -> new Line(KEY_DOWNLOADING, percent(status.progress()));
            case VERIFYING -> new Line(KEY_VERIFYING);
            case READY, BUILTIN -> new Line(KEY_SUCCESS);
            case UNSUPPORTED -> new Line(KEY_FAILED, "unsupported platform " + status.platform());
            case FAILED -> new Line(KEY_FAILED, status.error() == null || status.error().isBlank() ? "unknown error" : status.error());
        };
    }

    private static int percent(double progress) {
        if (!(progress >= 0.0)) {
            return 0;
        }
        return (int) Math.min(100L, Math.max(0L, (long) Math.floor(progress * 100.0)));
    }

    private void onStatus(NativeRuntime.Status next) {
        if (closed || next == null) {
            return;
        }
        mainThread.execute(() -> {
            if (!closed) {
                status = next;
            }
        });
    }

    private void publishLatest() {
        if (closed) {
            return;
        }
        mainThread.execute(() -> {
            if (!closed) {
                status = runtime.status();
            }
        });
    }

    public record Line(String key, Object... args) {
    }

    interface RuntimeView {
        RuntimeView NATIVE = new RuntimeView() {
            @Override
            public void addListener(Consumer<NativeRuntime.Status> listener) {
                NativeRuntime.addListener(listener);
            }

            @Override
            public void removeListener(Consumer<NativeRuntime.Status> listener) {
                NativeRuntime.removeListener(listener);
            }

            @Override
            public NativeRuntime.Status status() {
                return NativeRuntime.status();
            }

            @Override
            public CompletableFuture<NativeRuntime.State> downloadAsync() {
                return NativeRuntime.downloadAsync();
            }

            @Override
            public String platform() {
                return NativeRuntime.platform();
            }
        };

        void addListener(Consumer<NativeRuntime.Status> listener);

        void removeListener(Consumer<NativeRuntime.Status> listener);

        NativeRuntime.Status status();

        CompletableFuture<NativeRuntime.State> downloadAsync();

        String platform();
    }
}

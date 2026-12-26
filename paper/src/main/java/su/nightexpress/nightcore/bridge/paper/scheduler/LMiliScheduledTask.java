package su.nightexpress.nightcore.bridge.paper.scheduler;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import fun.bm.mili.api.CancellableTask;
import su.nightexpress.nightcore.bridge.scheduler.AdaptedTask;

/**
 * {@link AdaptedTask} handle for tasks submitted to the LMili unified
 * scheduler (LMili adaptation, not in upstream nightcore). Entity/location
 * tasks have no cancellable backend handle in the LMili API, so cancellation
 * is a flag checked before execution; async/delayed tasks also cancel their
 * backend {@link CancellableTask}.
 */
@NullMarked
public class LMiliScheduledTask implements AdaptedTask {

    private final Plugin                       plugin;
    private final boolean                      repeating;
    private final AtomicBoolean                cancelled = new AtomicBoolean();
    private final AtomicBoolean                running   = new AtomicBoolean();
    private final AtomicBoolean                done      = new AtomicBoolean();
    private final AtomicReference<CancellableTask> backend = new AtomicReference<>();

    @Nullable
    private volatile Runnable cancelHook;

    public LMiliScheduledTask(Plugin plugin, boolean repeating) {
        this.plugin = plugin;
        this.repeating = repeating;
    }

    void setBackend(CancellableTask backend) {
        this.backend.set(backend);
        if (this.cancelled.get()) {
            backend.cancel();
        }
    }

    void setCancelHook(Runnable cancelHook) {
        this.cancelHook = cancelHook;
    }

    void markDone() {
        this.done.set(true);
    }

    void execute(Runnable runnable) {
        if (this.cancelled.get()) {
            this.done.set(true);
            return;
        }
        this.running.set(true);
        try {
            runnable.run();
        }
        finally {
            this.running.set(false);
            if (!this.repeating) {
                this.done.set(true);
            }
        }
    }

    @Override
    public void cancel() {
        if (!this.cancelled.compareAndSet(false, true)) {
            return;
        }
        Runnable hook = this.cancelHook;
        if (hook != null) {
            hook.run();
        }
        CancellableTask handle = this.backend.get();
        if (handle != null) {
            handle.cancel();
        }
    }

    @Override
    public boolean isCancelled() {
        if (this.cancelled.get()) {
            return true;
        }
        CancellableTask handle = this.backend.get();
        return handle != null && handle.isCancelled() && !this.done.get();
    }

    @Override
    @NonNull
    public Plugin getOwningPlugin() {
        return this.plugin;
    }

    @Override
    public boolean isCurrentlyRunning() {
        return this.running.get();
    }

    @Override
    public boolean isRepeatingTask() {
        return this.repeating;
    }
}

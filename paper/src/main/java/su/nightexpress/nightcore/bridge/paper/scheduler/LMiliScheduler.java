package su.nightexpress.nightcore.bridge.paper.scheduler;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.java.JavaPlugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import fun.bm.mili.api.CancellableTask;
import fun.bm.mili.api.EntityOrphanedException;
import fun.bm.mili.api.Mili;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import su.nightexpress.nightcore.bridge.scheduler.AdaptedScheduler;
import su.nightexpress.nightcore.bridge.scheduler.AdaptedTask;

/**
 * LMili implementation of {@link AdaptedScheduler} (LMili adaptation, not in
 * upstream nightcore).
 *
 * <p>Detection order is LMili first (it is Folia-based), then Folia, then
 * Paper/Bukkit; see {@code PaperBridge.getScheduler}. This class is only
 * loaded reflectively after {@code Mili.isSupported()} confirms LMili, so the
 * {@code fun.bm.mili.api} types never break other servers.
 *
 * <p>Thread semantics match the other implementations: {@code runTask} and
 * its delayed/timer variants run on the global tick context (LMili's global
 * region scheduler bridge, same as Folia's global region), entity/location/
 * chunk tasks run in the owning region via the LMili unified scheduler, and
 * async tasks run on the unified scheduler's async facility. No threads are
 * created here; LMili plugins must use the unified scheduler.
 */
@NullMarked
public class LMiliScheduler implements AdaptedScheduler {

    private final JavaPlugin            plugin;
    private final GlobalRegionScheduler globalRegionScheduler;
    private final Set<AdaptedTask>      tracked = ConcurrentHashMap.newKeySet();

    public LMiliScheduler(JavaPlugin plugin) {
        this.plugin = plugin;
        this.globalRegionScheduler = plugin.getServer().getGlobalRegionScheduler();
    }

    @Override
    public void cancelTasks() {
        this.globalRegionScheduler.cancelTasks(this.plugin);
        this.tracked.forEach(AdaptedTask::cancel);
        this.tracked.clear();
    }

    @Override
    public AdaptedTask runTask(Runnable runnable) {
        return track(new FoliaScheduledTask(this.globalRegionScheduler.run(this.plugin, task -> runnable.run())));
    }

    @Override
    @Nullable
    public AdaptedTask runTask(Entity entity, Runnable runnable) {
        LMiliScheduledTask task = new LMiliScheduledTask(this.plugin, false);
        Mili.scheduler().forEntity(entity).run(ctx -> {
            try {
                ctx.getEntity();
            }
            catch (EntityOrphanedException ignored) {
                task.markDone();
                return; // entity removed before the task fired
            }
            task.execute(runnable);
        });
        return track(task);
    }

    @Override
    public AdaptedTask runTask(Location location, Runnable runnable) {
        LMiliScheduledTask task = new LMiliScheduledTask(this.plugin, false);
        Mili.scheduler().runAt(location, ctx -> task.execute(runnable));
        return track(task);
    }

    @Override
    public AdaptedTask runTask(Chunk chunk, Runnable runnable) {
        Location center = new Location(chunk.getWorld(), (chunk.getX() << 4) + 8, 0, (chunk.getZ() << 4) + 8);
        return this.runTask(center, runnable);
    }

    @Override
    public AdaptedTask runTaskAsync(Runnable runnable) {
        LMiliScheduledTask task = new LMiliScheduledTask(this.plugin, false);
        task.setBackend(Mili.scheduler().runAsyncCancellable(() -> task.execute(runnable)));
        return track(task);
    }

    @Override
    public AdaptedTask runTaskLater(Runnable runnable, long delay) {
        if (delay <= 0L) {
            return this.runTask(runnable);
        }
        return track(new FoliaScheduledTask(this.globalRegionScheduler.runDelayed(this.plugin,
            task -> runnable.run(), delay)));
    }

    @Override
    public AdaptedTask runTaskLaterAsync(Runnable runnable, long delay) {
        if (delay <= 0L) {
            return this.runTaskAsync(runnable);
        }
        LMiliScheduledTask task = new LMiliScheduledTask(this.plugin, false);
        task.setBackend(Mili.scheduler().runDelayedCancellable(() -> task.execute(runnable),
            ticksToMillis(delay), TimeUnit.MILLISECONDS));
        return track(task);
    }

    @Override
    public AdaptedTask runTaskTimer(Runnable runnable, long delay, long period) {
        return track(new FoliaScheduledTask(this.globalRegionScheduler.runAtFixedRate(this.plugin,
            task -> runnable.run(), fixDelay(delay), Math.max(1L, period))));
    }

    @Override
    public AdaptedTask runTaskTimerAsync(Runnable runnable, long delay, long period) {
        // The unified scheduler has no repeating primitive: self-reschedule a
        // delayed task. Rescheduling happens in finally so a throwing task
        // does not silently kill the chain, and a rejected submission
        // (already-cancelled handle) stops the chain with a warning instead
        // of leaving a live-looking handle with no task behind it.
        LMiliScheduledTask task = new LMiliScheduledTask(this.plugin, true);
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicReference<CancellableTask> pending = new AtomicReference<>();
        Runnable[] step = new Runnable[1];
        step[0] = () -> {
            if (!running.get()) {
                return;
            }
            try {
                task.execute(runnable);
            }
            catch (Throwable t) {
                this.plugin.getLogger().log(Level.WARNING, "Async timer task threw an exception", t);
            }
            finally {
                if (running.get()) {
                    scheduleStep(step[0], Math.max(1L, period), running, pending, task);
                }
            }
        };
        task.setCancelHook(() -> {
            running.set(false);
            CancellableTask handle = pending.getAndSet(null);
            if (handle != null) {
                handle.cancel();
            }
        });
        scheduleStep(step[0], delay, running, pending, task);
        return track(task);
    }

    private void scheduleStep(Runnable step, long delayTicks, AtomicBoolean running,
                              AtomicReference<CancellableTask> pending, LMiliScheduledTask task) {
        CancellableTask handle = Mili.scheduler().runDelayedCancellable(step,
            ticksToMillis(Math.max(0L, delayTicks)), TimeUnit.MILLISECONDS);
        pending.set(handle);
        task.setBackend(handle);
        if (handle.isCancelled() && running.compareAndSet(true, false)) {
            this.plugin.getLogger().warning(
                "LMili scheduler rejected an async timer submission; the timer chain was stopped.");
            task.markDone();
        }
    }

    private AdaptedTask track(AdaptedTask task) {
        this.tracked.add(task);
        return task;
    }

    private static long fixDelay(long delay) {
        return delay <= 0 ? 1L : delay;
    }

    private static long ticksToMillis(long ticks) {
        return ticks * 50L;
    }
}

package de.vault.hiphop.next;

import android.content.Context;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/** One durable queue instead of one competing Android job for every album. */
public final class QueueWorker extends Worker {
    private static final Object LOCK = new Object();
    private static final int LANES = 3;
    private static final long SESSION_MS = 90_000;
    private static final long[] RETRY_GAPS_MS = {60_000, 120_000, 300_000, 600_000, 1_200_000};

    public QueueWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    @NonNull @Override public Result doWork() {
        synchronized (LOCK) {
            if (isStopped()) return Result.retry();
            Context context = getApplicationContext();
            VaultStore store = new VaultStore(context);
            try {
                drain(store, VaultJobs.discogsToken(context), this::isStopped,
                        SystemClock.elapsedRealtime() + SESSION_MS);
                if (isStopped()) return Result.retry();
                Plan next = plan(store.queueEntries(), System.currentTimeMillis(), LANES);
                if (!next.ready().isEmpty()) VaultJobs.schedule(context);
                else if (next.delayMs() != Long.MAX_VALUE) VaultJobs.scheduleWake(context, next.delayMs());
                return Result.success();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return Result.retry();
            } catch (ExecutionException | RuntimeException unexpected) {
                return Result.retry();
            }
        }
    }

    private static void drain(VaultStore store, String token, BooleanSupplier stopped, long deadline)
            throws InterruptedException, ExecutionException {
        store.recoverInterrupted();
        ExecutorService lanes = Executors.newFixedThreadPool(LANES);
        try {
            while (!stopped.getAsBoolean() && SystemClock.elapsedRealtime() < deadline) {
                Plan next = plan(store.queueEntries(), System.currentTimeMillis(), LANES);
                if (next.ready().isEmpty()) break;
                var tasks = new ArrayList<java.util.concurrent.Callable<Void>>();
                for (long id : next.ready()) {
                    tasks.add(() -> {
                        if (!stopped.getAsBoolean()) AlbumWorker.process(store, id, (artist, title) -> {
                            JSONObject job = store.readJob(id);
                            JSONObject album = job == null ? null : store.album(job.optLong("albumId"));
                            return Metadata.lookup(artist, title, token, album, store.partial(id));
                        }, () -> stopped.getAsBoolean() || Thread.currentThread().isInterrupted());
                        return null;
                    });
                }
                for (var result : lanes.invokeAll(tasks)) result.get();
            }
        } finally {
            lanes.shutdownNow();
        }
    }

    record Plan(List<Long> ready, long delayMs) {}

    static Plan plan(List<VaultStore.QueueEntry> entries, long now, int limit) {
        var ready = new ArrayList<Long>();
        long delay = Long.MAX_VALUE;
        // The store returns not-yet-attempted work before retries.
        for (VaultStore.QueueEntry entry : entries) {
            long remaining = 0;
            if ("retry".equals(entry.status()) && entry.updated() <= now) {
                int slot = Math.max(0, Math.min(entry.attempts() - 1, RETRY_GAPS_MS.length - 1));
                remaining = RETRY_GAPS_MS[slot] - (now - entry.updated());
            }
            if (remaining <= 0) {
                ready.add(entry.id());
                if (ready.size() == limit) break;
            } else delay = Math.min(delay, remaining);
        }
        return new Plan(ready, delay);
    }
}

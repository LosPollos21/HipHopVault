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
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.concurrent.atomic.AtomicInteger;

/** One durable queue instead of one competing Android job for every album. */
public final class QueueWorker extends Worker {
    private static final Object LOCK = new Object();
    private static final AtomicInteger FOREGROUND_WAITERS = new AtomicInteger();
    static final long FOREGROUND_MS = 45 * 60_000L;
    private static final int LANES = 3;
    private static final long SESSION_MS = 90_000;
    private static final long[] RETRY_GAPS_MS = {60_000, 120_000, 300_000, 600_000, 1_200_000};

    private static final java.util.concurrent.ConcurrentMap<Long, Metadata.CancelToken> ACTIVE =
            new java.util.concurrent.ConcurrentHashMap<>();

    static void cancelRequests(List<Long> ids) {
        for (Long id : ids) {
            Metadata.CancelToken token = ACTIVE.get(id);
            if (token != null) token.cancel();
        }
    }

    public QueueWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    @NonNull @Override public Result doWork() {
        synchronized (LOCK) {
            if (isStopped()) return Result.retry();
            if (FOREGROUND_WAITERS.get() > 0) return Result.success();
            Context context = getApplicationContext();
            VaultStore store = new VaultStore(context);
            try {
                drain(store, VaultJobs.discogsToken(context),
                        () -> isStopped() || FOREGROUND_WAITERS.get() > 0,
                        SystemClock.elapsedRealtime() + SESSION_MS, null);
                if (isStopped()) return Result.retry();
                if (FOREGROUND_WAITERS.get() == 0) scheduleNext(context, store);
                return Result.success();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return Result.retry();
            } catch (ExecutionException | RuntimeException unexpected) {
                return Result.retry();
            }
        }
    }

    static void runForeground(Context context, BooleanSupplier stopped, IntConsumer update) {
        FOREGROUND_WAITERS.incrementAndGet();
        try {
            synchronized (LOCK) {
                if (!stopped.getAsBoolean()) {
                    VaultStore store = new VaultStore(context);
                    drain(store, VaultJobs.discogsToken(context), stopped,
                            SystemClock.elapsedRealtime() + FOREGROUND_MS, update);
                }
            }
        } catch (InterruptedException stoppedEarly) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | RuntimeException unexpected) {
            // The durable queue will resume through its ordinary worker.
        } finally {
            if (FOREGROUND_WAITERS.decrementAndGet() == 0)
                scheduleNext(context, new VaultStore(context));
        }
    }

    private static void scheduleNext(Context context, VaultStore store) {
        Plan next = plan(store.queueEntries(), System.currentTimeMillis(), LANES);
        if (!next.ready().isEmpty()) VaultJobs.schedule(context);
        else if (next.delayMs() != Long.MAX_VALUE) VaultJobs.scheduleWake(context, next.delayMs());
    }

    private static void drain(VaultStore store, String token, BooleanSupplier stopped, long deadline,
            IntConsumer update) throws InterruptedException, ExecutionException {
        drain(store, stopped, deadline, update, (id, artist, title, call) -> {
            JSONObject job = store.readJob(id);
            JSONObject album = job == null ? null : store.album(job.optLong("albumId"));
            return lookupAlbum(album, artist, title, token, store.partial(id), call.request(false));
        });
    }

    static JSONObject lookupAlbum(JSONObject album, String artist, String title, String token,
            JSONObject previous, Metadata.CatalogRequest request) throws java.io.IOException, org.json.JSONException {
        if (album != null && album.has("_scanEdition"))
            return Metadata.scannedEditionDetails(album, token, request);
        return Metadata.lookup(artist, title, token, album, previous, request);
    }

    interface JobLookup {
        JSONObject lookup(long id, String artist, String title, Metadata.CancelToken call)
                throws java.io.IOException, org.json.JSONException;
    }

    // Maintain three lanes without making a fast response wait for its slow neighbors.
    static void drain(VaultStore store, BooleanSupplier stopped, long deadline, IntConsumer update,
            JobLookup lookup) throws InterruptedException, ExecutionException {
        store.recoverInterrupted();
        ExecutorService pool = Executors.newFixedThreadPool(LANES);
        var completion = new java.util.concurrent.ExecutorCompletionService<Long>(pool);
        var inFlight = new java.util.HashSet<Long>();
        var abandoned = new java.util.concurrent.atomic.AtomicBoolean();
        BooleanSupplier halt = () -> stopped.getAsBoolean() || abandoned.get();
        try {
            while (!halt.getAsBoolean()) {
                List<VaultStore.QueueEntry> entries = store.queueEntries();
                if (update != null) update.accept(entries.size());
                int free = LANES - inFlight.size();
                if (free > 0 && SystemClock.elapsedRealtime() < deadline) {
                    var eligible = new ArrayList<VaultStore.QueueEntry>();
                    for (VaultStore.QueueEntry entry : entries)
                        if (!inFlight.contains(entry.id())) eligible.add(entry);
                    for (long id : plan(eligible, System.currentTimeMillis(), free).ready()) {
                        inFlight.add(id);
                        completion.submit(() -> {
                            Metadata.CancelToken call = new Metadata.CancelToken();
                            ACTIVE.put(id, call);
                            try {
                                if (!halt.getAsBoolean()) AlbumWorker.process(store, id,
                                        (artist, title) -> lookup.lookup(id, artist, title, call),
                                        () -> halt.getAsBoolean() || call.cancelled() || Thread.currentThread().isInterrupted());
                            } finally {
                                ACTIVE.remove(id, call);
                            }
                            return id;
                        });
                    }
                }
                if (inFlight.isEmpty()) break;
                var completed = completion.poll(250, TimeUnit.MILLISECONDS);
                if (completed != null) inFlight.remove(completed.get());
            }
        } finally {
            abandoned.set(true);
            cancelRequests(new ArrayList<>(inFlight));
            pool.shutdownNow();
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

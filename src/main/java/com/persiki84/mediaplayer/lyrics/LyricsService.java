package com.persiki84.mediaplayer.lyrics;

import com.persiki84.mediaplayer.Mediaplayer;
import com.persiki84.mediaplayer.media.MediaTrack;
import net.fabricmc.loader.api.FabricLoader;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// WHY: на быстром перелистывании каждый трек просил бы текст у сервера. Запрос уходит только для
// WHY: трека, который продержался SETTLE_MS, по одному за раз, не чаще раза в GAP_MS и не больше
// WHY: MINUTE_LIMIT в минуту; на отказ сервера пауза растёт вдвое. Ответ кладётся под ключом своего
// WHY: трека, и остров берёт его только для того же ключа, поэтому опоздавший ответ чужой песни не
// WHY: встаёт поверх текущей
public final class LyricsService {
    private static final long DISK_SETTLE_MS = 250L;
    private static final long SETTLE_MS = 1200L;
    private static final long GAP_MS = 3000L;
    private static final int MINUTE_LIMIT = 10;
    private static final long MINUTE_MS = 60_000L;
    private static final long RETRY_BASE_MS = 15_000L;
    private static final long RETRY_MAX_MS = 120_000L;
    private static final int MEMORY_LIMIT = 64;

    private static final Object lock = new Object();
    private static final Map<String, LyricsOutcome> memory = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, LyricsOutcome> eldest) {
            return size() > MEMORY_LIMIT;
        }
    };
    private static final ArrayDeque<Long> recent = new ArrayDeque<>();

    private static MediaTrack queried = MediaTrack.NONE;
    private static TrackQuery query;
    private static String queryKey = "";
    private static String wanted = "";
    private static long wantedAt;
    private static boolean diskChecked;
    private static boolean flying;
    private static long quietUntil;
    private static int failures;
    private static ExecutorService worker;
    private static LyricsSources sources;
    private static LyricsCache cache;
    private static BridgeDrop checkedDrop;
    private static LyricsOutcome checkedOffer = LyricsOutcome.MISSING;
    private static String checkedKey = "";

    private LyricsService() {}

    // WHY: лимиты и паузы считаются по монотонным часам: перевод системных часов назад иначе
    // WHY: запирал бы запросы до тех пор, пока время не догонит прошлую отметку
    public static Lyrics lyrics(MediaTrack track) {
        long now = System.nanoTime() / 1_000_000L;
        if (query == null || !track.sameTrack(queried) || query.stale(track.durationMs())) {
            queried = track;
            query = TrackQuery.of(track);
            queryKey = query.key();
        }
        if (track.blind() || !query.searchable()) return Lyrics.NONE;

        synchronized (lock) {
            String key = queryKey;
            LyricsOutcome known = memory.get(key);
            LyricsOutcome offer = bridged(query, key);
            if (known == offer) return known.lyrics();
            // Line-only Spotify can be shown while looking for words. Do not let
            // a disk miss or an in-flight public lookup overwrite a better result.
            if (known == null) schedule(query, key, now, offer.authoritative());
            if (offer.found() && offer.beats(known)) {
                if (known != null || offer.authoritative() && diskChecked && key.equals(wanted)) {
                    memory.put(key, offer);
                    persist(key, offer);
                }
                return offer.lyrics();
            }
            return known != null ? known.lyrics() : Lyrics.NONE;
        }
    }

    private static void schedule(TrackQuery target, String key, long now, boolean skipNetwork) {
        if (!key.equals(wanted)) {
            wanted = key;
            wantedAt = now;
            diskChecked = false;
            return;
        }
        if (flying) return;
        if (!diskChecked && now - wantedAt >= DISK_SETTLE_MS) {
            launch(() -> fromDisk(target, key));
        } else if (!skipNetwork && diskChecked && now - wantedAt >= SETTLE_MS && now >= quietUntil && allowed(now)) {
            recent.addLast(now);
            launch(() -> fromNetwork(target, key));
        }
    }

    private static boolean allowed(long now) {
        while (!recent.isEmpty() && now - recent.peekFirst() > MINUTE_MS) recent.pollFirst();
        Long last = recent.peekLast();
        return recent.size() < MINUTE_LIMIT && (last == null || now - last >= GAP_MS);
    }

    private static LyricsOutcome bridged(TrackQuery target, String key) {
        BridgeDrop drop = SpotifyBridge.latest();
        if (drop != checkedDrop || !key.equals(checkedKey)) {
            checkedDrop = drop;
            checkedKey = key;
            checkedOffer = drop != null && drop.fits(target) ? drop.outcome() : LyricsOutcome.MISSING;
        }
        return checkedOffer;
    }

    private static void persist(String key, LyricsOutcome outcome) {
        worker().execute(() -> cache().write(key, outcome, System.currentTimeMillis()));
    }

    private static ExecutorService worker() {
        if (worker == null) worker = Executors.newSingleThreadExecutor(LyricsService::thread);
        return worker;
    }

    private static void launch(Runnable task) {
        flying = true;
        worker().execute(() -> {
            try {
                task.run();
            } catch (RuntimeException error) {
                Mediaplayer.LOGGER.warn("lyrics lookup failed: {}", error.toString());
            } finally {
                synchronized (lock) {
                    flying = false;
                }
            }
        });
    }

    private static Thread thread(Runnable body) {
        Thread thread = new Thread(body, "glassmediaplayer-lyrics");
        thread.setDaemon(true);
        return thread;
    }

    private static void fromDisk(TrackQuery target, String key) {
        LyricsOutcome stored = cache().read(key, target.durationMs(), System.currentTimeMillis());
        synchronized (lock) {
            if (stored != null && stored.beats(memory.get(key))) memory.put(key, stored);
            if (key.equals(wanted)) diskChecked = true;
        }
    }

    private static void fromNetwork(TrackQuery target, String key) {
        LyricsOutcome outcome;
        try {
            outcome = sources().find(target);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return;
        }
        synchronized (lock) {
            settle(key, outcome, System.nanoTime() / 1_000_000L);
        }
    }

    private static void settle(String key, LyricsOutcome outcome, long now) {
        if (outcome.kind() == LyricsOutcome.Kind.FAILED) {
            failures = Math.min(failures + 1, 10);
            quietUntil = now + Math.min(RETRY_MAX_MS, RETRY_BASE_MS << (failures - 1));
            return;
        }
        failures = 0;
        if (outcome.beats(memory.get(key))) {
            memory.put(key, outcome);
            persist(key, outcome);
        }
    }

    private static LyricsSources sources() {
        if (sources == null) sources = new LyricsSources(agent());
        return sources;
    }

    private static LyricsCache cache() {
        if (cache == null) cache = new LyricsCache(FabricLoader.getInstance().getGameDir()
                .resolve(Mediaplayer.MOD_ID).resolve("lyrics"));
        return cache;
    }

    private static String agent() {
        String version = FabricLoader.getInstance().getModContainer(Mediaplayer.MOD_ID)
                .map(container -> container.getMetadata().getVersion().getFriendlyString()).orElse("dev");
        return "GlassMediaPlayerIsland/" + version + " (https://github.com/pers1k1/Mediaplayer)";
    }
}

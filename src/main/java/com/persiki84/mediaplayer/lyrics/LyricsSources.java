package com.persiki84.mediaplayer.lyrics;

// Check the local bridge between network calls. An unavailable provider is
// different from a confirmed miss, which is cached for a day.
final class LyricsSources {
    private static final long SOURCE_PAUSE_MS = 400L;

    private final LrclibClient lrclib;
    private final NeteaseClient netease;
    private final KugouClient kugou;

    LyricsSources(String agent) {
        LyricsHttp http = new LyricsHttp(agent);
        lrclib = new LrclibClient(http);
        netease = new NeteaseClient(http);
        kugou = new KugouClient(http);
    }

    LyricsOutcome find(TrackQuery query) throws InterruptedException {
        LyricsOutcome bridged = bridged(query);
        if (bridged.authoritative()) return bridged;

        LyricsOutcome primary = lrclib.find(query);
        if (primary.worded()) return primary;

        Thread.sleep(SOURCE_PAUSE_MS);
        bridged = bridged(query);
        if (bridged.authoritative()) return bridged;
        LyricsOutcome secondary = netease.find(query);
        if (secondary.worded()) return secondary;
        Thread.sleep(SOURCE_PAUSE_MS);
        bridged = bridged(query);
        if (bridged.authoritative()) return bridged;
        LyricsOutcome tertiary = kugou.find(query);
        if (tertiary.worded()) return tertiary;
        if (bridged.found()) return bridged;
        if (primary.found()) return primary;
        if (secondary.found()) return secondary;
        boolean failed = primary.kind() == LyricsOutcome.Kind.FAILED || secondary.kind() == LyricsOutcome.Kind.FAILED
                || tertiary.kind() == LyricsOutcome.Kind.FAILED;
        return failed ? LyricsOutcome.FAILED : LyricsOutcome.MISSING;
    }

    static LyricsOutcome bridged(TrackQuery query) {
        BridgeDrop drop = SpotifyBridge.latest();
        return drop != null && drop.fits(query) ? drop.outcome() : LyricsOutcome.MISSING;
    }
}

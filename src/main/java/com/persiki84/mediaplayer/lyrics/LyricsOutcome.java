package com.persiki84.mediaplayer.lyrics;

record LyricsOutcome(Kind kind, Lyrics lyrics, String source, Format format, Origin origin) {
    static final LyricsOutcome MISSING = new LyricsOutcome(Kind.MISSING, Lyrics.NONE, "", Format.LRC, Origin.PUBLIC);
    static final LyricsOutcome FAILED = new LyricsOutcome(Kind.FAILED, Lyrics.NONE, "", Format.LRC, Origin.PUBLIC);

    enum Kind { FOUND, MISSING, FAILED }
    enum Origin { PUBLIC, SPOTIFY, SPICY }

    enum Format {
        LRC("lrc"),
        YRC("yrc");

        private final String id;

        Format(String id) {
            this.id = id;
        }

        String id() {
            return id;
        }

        Lyrics parse(String source, long durationMs) {
            return this == YRC ? YrcParser.parse(source, durationMs) : LrcParser.parse(source, durationMs);
        }

        static Format byId(String id) {
            return YRC.id.equals(id) ? YRC : LRC;
        }
    }

    static LyricsOutcome found(String source, Format format, long durationMs) {
        Lyrics lyrics = format.parse(source, durationMs);
        return lyrics.present() ? new LyricsOutcome(Kind.FOUND, lyrics, source, format, Origin.PUBLIC) : MISSING;
    }

    LyricsOutcome from(Origin provider) {
        return found() ? new LyricsOutcome(kind, lyrics, source, format, provider) : this;
    }

    private int priority() {
        if (!found()) return 0;
        if (origin == Origin.SPICY) return worded() ? 6 : 5;
        if (origin == Origin.SPOTIFY) return worded() ? 4 : 2;
        return worded() ? 3 : 1;
    }

    boolean beats(LyricsOutcome previous) {
        return previous == null || previous != this && priority() > previous.priority();
    }

    boolean authoritative() {
        return origin == Origin.SPICY || origin == Origin.SPOTIFY && worded();
    }

    boolean found() {
        return kind == Kind.FOUND;
    }

    boolean worded() {
        return found() && lyrics.worded();
    }
}

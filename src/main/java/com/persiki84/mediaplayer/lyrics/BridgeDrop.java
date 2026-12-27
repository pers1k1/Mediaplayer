package com.persiki84.mediaplayer.lyrics;

record BridgeDrop(String title, String artist, long durationMs, LyricsOutcome outcome) {
    boolean fits(TrackQuery query) {
        // A substring match would accept a delayed parcel for "One" while "Someone" is playing.
        return TrackQuery.fold(TrackQuery.strip(title)).equals(TrackQuery.fold(query.title()))
                && TrackMatch.fits(query, title, artist, durationMs / 1000.0);
    }
}

package com.persiki84.mediaplayer.lyrics;

import com.google.gson.Gson;
import com.persiki84.mediaplayer.media.MediaSource;
import com.persiki84.mediaplayer.media.MediaTrack;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LyricsTest {
    private static final String YRC = """
            [0,2000](0,800,0)A😀 (800,1200,0)Б
            [2000,3000](2000,500,0)за(2500,2500,0)ряд
            [5000,1000](5000,1000,0)В
            [6000,40000](6000,300,0)Г (6300,39700,0)Д
            """;
    private static final String LRC = "[00:00]A\n[00:02]Б\n[00:05]В\n[00:06]Г";
    private static final String ORIGIN = "https://xpui.app.spotify.com";

    private static String packet(String source) {
        return new Gson().toJson(Map.of("v", 1, "source", source, "title", "One", "artist", "Artist",
                "durationMs", 30000, "format", "yrc", "text", YRC));
    }

    @Test void delayedBridgeAndCachePriorities(@TempDir Path temp) throws Exception {
        LyricsOutcome spicy = BridgeParcel.read(packet("spicy")).outcome();
        LyricsOutcome spotify = BridgeParcel.read(packet("spotify")).outcome();
        LyricsOutcome library = LyricsOutcome.found(YRC, LyricsOutcome.Format.YRC, 30000);
        LyricsOutcome line = LyricsOutcome.found(LRC, LyricsOutcome.Format.LRC, 30000);
        assertTrue(spicy.beats(spotify));
        assertTrue(line.from(LyricsOutcome.Origin.SPICY).beats(spotify));
        assertTrue(spotify.beats(library));
        assertTrue(library.beats(line.from(LyricsOutcome.Origin.SPOTIFY)));
        assertFalse(library.beats(spicy));
        assertFalse(LyricsOutcome.MISSING.beats(spicy));
        assertFalse(spicy.beats(spicy));
        LyricsCache cache = new LyricsCache(temp);
        cache.write("track", spicy, 1000);
        assertEquals(spicy, cache.read("track", 30000, 2000));
        cache.write("miss", LyricsOutcome.MISSING, 1000);
        assertNull(cache.read("miss", 30000, 86401000));
    }

    @Test void wrongTrackAndMalformedVersion() throws Exception {
        BridgeDrop drop = BridgeParcel.read(packet("spicy"));
        assertTrue(drop.fits(new TrackQuery("One", "Artist", "Artist", 30000)));
        assertFalse(drop.fits(new TrackQuery("Someone", "Artist", "Artist", 30000)));
        assertFalse(drop.fits(new TrackQuery("One", "Artist", "Artist", 34000)));
        assertFalse(drop.fits(new TrackQuery("One", "Other", "Other", 30000)));
        assertNull(BridgeParcel.read(packet("spicy").replace("\"v\":1", "\"v\":1.2")));
        assertTrue(new TrackQuery("One", "", "", 14900).stale(15100));
    }

    @Test void unicodeAndClipping() {
        Lyrics lyrics = YrcParser.parse(YRC, 30000);
        assertEquals("A😀 Б", lyrics.lines().getFirst().text());
        assertEquals(new LyricWord(800, 2000, 3, 1), lyrics.lines().getFirst().words().getLast());
        assertEquals("заряд", lyrics.lines().get(1).text());
        assertEquals(30000, lyrics.lines().getLast().words().getLast().endMs());
        assertEquals("АБ", LyricText.clean("АБ В", 3));
        assertEquals(4, YrcParser.parse("[0,1](0,1,0)X\n" + YRC, 30000).lines().size());
        assertTrue(YrcParser.parse("[0,1](0,1,0)X\n" + YRC, 30000).lines().getFirst().words().size() > 1);
    }

    @Test void lateEnhancedLrcWordKeepsItsTime() {
        Lyrics lyrics = LrcParser.parse(LRC.replace("]A", "]<00:00.00>A <00:01.80>B"), 30000);
        assertEquals(1800, lyrics.lines().getFirst().words().getLast().startMs());
        assertEquals(2000, lyrics.lines().getFirst().words().getLast().endMs());
    }

    @Test void pauseAndSeek() {
        Lyrics lyrics = YrcParser.parse(YRC, 30000);
        MediaTrack track = new MediaTrack(MediaSource.SPOTIFY, MediaSource.SPOTIFY, "Spotify", "One",
                "Artist", "", true, false, 5000, 30000, 1000, 0, 0);
        assertEquals(3, lyrics.lineAt(track.elapsedMs(2500)));
        assertEquals(0, lyrics.lineAt(track.retimed(false, 500, 3000).elapsedMs(30000)));
        assertEquals(1, lyrics.lineAt(track.retimed(true, 500, 3000).elapsedMs(4500)));
        assertEquals(-1, lyrics.lineAt(-1));
    }

    @Test void loopbackValidation() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<BridgeDrop> received = new AtomicReference<>();
        server.createContext("/lyrics", new BridgeExchange(received::set));
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/lyrics";
            assertEquals(403, post(client, url, "https://spotify.com.invalid", packet("spicy")));
            assertEquals(404, post(client, url + "/extra", ORIGIN, packet("spicy")));
            assertEquals(422, post(client, url, ORIGIN, "{}"));
            assertEquals(413, post(client, url, ORIGIN, "x".repeat(600 * 1024 + 1)));
            assertNull(received.get());
            assertEquals(204, post(client, url, ORIGIN, packet("spicy")));
            assertEquals(LyricsOutcome.Origin.SPICY, received.get().outcome().origin());
        } finally {
            server.stop(0);
        }
    }

    private static int post(HttpClient client, String url, String origin, String body) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("Origin", origin).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}

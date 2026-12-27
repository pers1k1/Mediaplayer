(function GlassLyricsBridge() {
    const ENDPOINT = "http://127.0.0.1:47823/lyrics";
    const SPOTIFY_LYRICS = "https://spclient.wg.spotify.com/color-lyrics/v2/track/";
    const SPICY_CACHE = "SpicyLyrics_LyricsStore_g1";
    const SPICY_CACHE_VERSIONS = new Set([6, 7]);
    const SPICY_POLL_MS = [0, 800, 1600, 3200, 6400];
    const RESEND_MS = 10000;
    const PARCEL_VERSION = 1;
    const SUNG = /[\p{L}\p{N}]/u;
    const SYNCED = new Set(["LINE_SYNCED", "SYLLABLE_SYNCED"]);

    if (!window.Spicetify?.Player?.addEventListener) {
        setTimeout(GlassLyricsBridge, 300);
        return;
    }

    let turn = 0;
    let active = null;

    const millis = (seconds) => Number.isFinite(seconds) ? Math.round(seconds * 1000) : NaN;
    const flat = (text) => String(text ?? "").replace(/[\r\n]+/g, " ");
    const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

    function trackOf(item) {
        const uri = item?.uri ?? "";
        if (!/^spotify:track:[A-Za-z0-9]+$/.test(uri)) return null;
        const artists = Array.isArray(item.artists) ? item.artists.map(artist => artist?.name).filter(Boolean).join(", ") : "";
        return {
            id: uri.split(":")[2],
            title: item.name ?? item.metadata?.title ?? "",
            artist: artists || item.metadata?.artist_name || "",
            durationMs: Number(item.duration?.milliseconds ?? item.metadata?.duration ?? Spicetify.Player.getDuration?.()),
        };
    }

    function yrcLine(start, end, words) {
        return `[${start},${Math.max(1, end - start)}]${words}`;
    }

    function yrcWord(start, end, text) {
        return `(${start},${Math.max(1, end - start)},0)${text}`;
    }

    function validSpan(start, end, duration) {
        return Number.isSafeInteger(start) && Number.isSafeInteger(end) &&
            start >= 0 && end > start && end <= duration + 5000;
    }

    function packet(source, lines) {
        if (lines.length < 4 || lines.length > 2000) return null;
        const text = lines.join("\n");
        return text.length <= 512 * 1024 ? { source, format: "yrc", text } : null;
    }

    function fromSpicyData(data, duration) {
        if (!Array.isArray(data?.Content) || data.Content.length > 2000) return null;
        const lines = [];
        for (const entry of data.Content) {
            const line = data.Type === "Syllable" ? entry?.Lead : data.Type === "Line" ? entry : null;
            if (!line) continue;
            const start = millis(line.StartTime);
            const end = millis(line.EndTime);
            if (!validSpan(start, end, duration)) continue;
            if (data.Type === "Line") {
                const text = flat(line.Text).trim();
                if (text) lines.push(yrcLine(start, end, yrcWord(start, end, text)));
                continue;
            }
            if (!Array.isArray(line.Syllables) || line.Syllables.length > 256) continue;
            let words = "";
            let previous = start;
            for (const part of line.Syllables) {
                const a = millis(part?.StartTime);
                const b = millis(part?.EndTime);
                if (!validSpan(a, b, duration) || a < previous || a >= end) {
                    words = "";
                    break;
                }
                previous = a;
                words += yrcWord(a, Math.min(end, b), flat(part.Text) + (part.IsPartOfWord ? "" : " "));
            }
            if (words) lines.push(yrcLine(start, end, words.trimEnd()));
        }
        return packet("spicy", lines);
    }

    // WHY: Spicy Lyrics сам тянет текст на каждую смену трека и кладёт его в Cache Storage клиента.
    // WHY: Мост только читает этот кеш и не шлёт своих запросов на сервер Spicy Lyrics
    async function fromSpicy({ id, durationMs }) {
        if (!("caches" in window) || !(await caches.has(SPICY_CACHE))) return null;
        const response = await (await caches.open(SPICY_CACHE)).match(`/${id}`);
        if (!response) return null;
        const stored = await response.json();
        if (!SPICY_CACHE_VERSIONS.has(stored?.CacheVersion) || !Number.isFinite(stored.ExpiresAt)
            || stored.ExpiresAt < Date.now()) return null;
        return fromSpicyData(stored.Content, durationMs);
    }

    async function waitSpicy(track, mine) {
        for (const delay of SPICY_POLL_MS) {
            await pause(delay);
            if (mine !== turn) return null;
            const found = await fromSpicy(track).catch(() => null);
            if (found?.text) return found;
        }
        return null;
    }

    function time(value) {
        return typeof value === "number" || (typeof value === "string" && /^\d+$/.test(value))
            ? Number(value) : NaN;
    }

    // Spotify can supply absolute starts and character counts instead of
    // separate text. If boundaries are ambiguous, keep the full line intact.
    function spotifyWords(line, text, start, end) {
        const parts = line.syllables;
        if (!Array.isArray(parts) || parts.length < 2 || parts.length > 256) return null;
        const points = Array.from(text);
        const counts = parts.map(part => time(part?.numChars));
        if (!counts.every(n => Number.isSafeInteger(n) && n > 0)) return null;
        const total = counts.reduce((a, b) => a + b, 0);
        if (total !== points.length && total !== text.length) return null;
        const starts = parts.map(part => time(part.startTimeMs ?? part.startMs));
        let offset = 0;
        let words = "";
        for (let i = 0; i < parts.length; i++) {
            const a = starts[i];
            const next = starts[i + 1] ?? end;
            if (!Number.isSafeInteger(a) || a < start || a >= next || next > end) return null;
            const b = time(parts[i].endTimeMs);
            const stop = offset + counts[i];
            const piece = total === points.length ? points.slice(offset, stop).join("") : text.slice(offset, stop);
            if (/[\uD800-\uDBFF]$/.test(piece)) return null;
            words += yrcWord(a, b > a && b <= next ? b : next, piece);
            offset = stop;
        }
        return words;
    }

    async function fromSpotify({ id, durationMs }) {
        if (!Spicetify.CosmosAsync?.get) return null;
        const url = `${SPOTIFY_LYRICS}${id}?format=json&vocalRemoval=false&market=from_token`;
        const body = await Spicetify.CosmosAsync.get(url).catch(() => null);
        const lyrics = body?.lyrics;
        if (!SYNCED.has(lyrics?.syncType) || !Array.isArray(lyrics.lines)) return null;
        if (lyrics.lines.length > 2000) return null;
        const lines = [];
        for (let i = 0; i < lyrics.lines.length; i++) {
            const line = lyrics.lines[i];
            const text = flat(line?.words);
            const start = time(line?.startTimeMs);
            if (!SUNG.test(text) || !Number.isSafeInteger(start) || start < 0 || start >= durationMs) continue;
            const next = time(lyrics.lines[i + 1]?.startTimeMs);
            const boundary = next > start && next <= durationMs ? next : durationMs;
            const finish = time(line.endTimeMs);
            const end = finish > start ? Math.min(finish, boundary) :
                Math.min(boundary, start + Math.max(1200, Array.from(text).length * 165));
            const words = spotifyWords(line, text, start, finish > start ? end : boundary);
            lines.push(yrcLine(start, words && !(finish > start) ? boundary : end, words || yrcWord(start, end, text.trim())));
        }
        return packet("spotify", lines);
    }

    async function deliver(state) {
        if (state !== active || !state.best || state.sending) return;
        const parcel = state.best;
        state.sending = true;
        const reply = await fetch(ENDPOINT, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(parcel),
            signal: AbortSignal.timeout(4000),
            redirect: "error",
        }).catch(() => null);
        state.sending = false;
        if (state !== active) return;
        if (state.best !== parcel) return deliver(state);
        if (reply?.status === 413 || reply?.status === 422) {
            state.best = parcel.source === "spicy" ? state.spotify : null;
            return deliver(state);
        }
        state.sent = reply?.ok === true;
    }

    function parcelOf(track, lyrics) {
        return { v: PARCEL_VERSION, title: track.title, artist: track.artist, durationMs: track.durationMs, ...lyrics };
    }

    function relay() {
        const track = trackOf(Spicetify.Player.data?.item);
        const mine = ++turn;
        active = null;
        if (!track || !track.title || !Number.isFinite(track.durationMs) || track.durationMs < 15000) return;
        const state = active = { track, best: null, spotify: null, sending: false, sent: false,
            waitingForPlayer: !Spicetify.CosmosAsync?.get };
        function offer(lyrics) {
            if (!lyrics || state !== active) return;
            const parcel = parcelOf(track, lyrics);
            if (lyrics.source === "spotify") state.spotify = parcel;
            if (state.best?.source === "spicy") return;
            state.best = parcel;
            state.sent = false;
            return deliver(state);
        }
        state.offer = offer;
        waitSpicy(track, mine).then(offer).catch(() => {});
        fromSpotify(track).then(offer).catch(() => {});
    }

    setInterval(async () => {
        const state = active;
        const current = trackOf(Spicetify.Player.data?.item);
        if (current?.id !== state?.track.id || (state?.waitingForPlayer && Spicetify.CosmosAsync?.get)) return relay();
        if (!state || state.sending) return;
        if (state.best?.source !== "spicy") {
            const late = await fromSpicy(state.track).catch(() => null);
            if (late) return state.offer(late);
        }
        if (!state.best) return;
        if (state.sent) {
            const status = await fetch(ENDPOINT + "/status", { cache: "no-store",
                signal: AbortSignal.timeout(3000), redirect: "error" }).catch(() => null);
            if (status?.status !== 204) return;
            state.sent = false;
        }
        await deliver(state);
    }, RESEND_MS);

    Spicetify.Player.addEventListener("songchange", relay);
    relay();
})();

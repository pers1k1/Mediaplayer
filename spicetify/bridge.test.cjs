const test = require("node:test");
const assert = require("node:assert/strict");
const vm = require("node:vm");
const code = require("node:fs").readFileSync(__dirname + "/glass-lyrics-bridge.js", "utf8");
const flush = () => new Promise(resolve => setImmediate(resolve));
const song = id => ({ uri: "spotify:track:" + id, name: id, artists: [{ name: "test" }], duration: { milliseconds: 30000 } });
const lines = Array.from({ length: 4 }, (_, n) => n * 3000);
const spotify = () => ({ lyrics: { syncType: "SYLLABLE_SYNCED", lines: lines.map(t => ({
    words: "A😀 Б", startTimeMs: String(t), endTimeMs: String(t + 2100),
    syllables: [{ startTimeMs: t, numChars: 3 }, { startTimeMs: t + 800, numChars: 1 }]
})) } });
const spicy = version => ({ CacheVersion: version, ExpiresAt: Date.now() + 60000, Content: {
    Type: "Syllable", Content: lines.map(t => ({ Lead: { StartTime: t / 1000, EndTime: t / 1000 + 2,
        Syllables: [{ Text: "за", StartTime: t / 1000, EndTime: t / 1000 + 0.3, IsPartOfWord: true },
            { Text: "ряд", StartTime: t / 1000 + 0.3, EndTime: t / 1000 + 2 }] } }))
} });

function run(get, cache) {
    const api = { sent: [], cache, response: 204, status: 200 };
    const Player = { data: { item: song("first") }, addEventListener(name, fn) { api.change = fn; } };
    const context = {
        Spicetify: { Player, CosmosAsync: { get } },
        setTimeout: resolve => queueMicrotask(resolve), setInterval: f => api.tick = f, AbortSignal,
        caches: { has: async () => !!api.cache, open: async () => ({
            match: async path => path === "/" + Player.data.item.name ? { json: async () => api.cache } : null
        }) },
        fetch: async (url, opts) => {
            assert.ok(url.startsWith("http://127.0.0.1:47823/lyrics"));
            if (url.endsWith("/status")) return { status: api.status };
            api.sent.push(JSON.parse(opts.body));
            return { status: api.response, ok: api.response === 204 };
        }
    };
    context.window = context;
    vm.runInNewContext(code, context);
    api.switch = id => { Player.data.item = song(id); api.change(); };
    return api;
}

for (const version of [6, 7]) test("Spicy cache v" + version + " wins even if Spotify stalls", async () => {
    let finish;
    const api = run(() => new Promise(resolve => finish = resolve), spicy(version));
    await flush();
    assert.equal(api.sent.length, 1);
    assert.equal(api.sent[0].source, "spicy");
    assert.ok(api.sent[0].text.startsWith("[0,2000](0,300,0)за(300,1700,0)ряд"));
    finish(spotify());
    await flush();
    assert.equal(api.sent.length, 1);
});

test("Spotify keeps absolute times and Unicode boundaries, invalid counts fall back per line", async () => {
    const data = spotify();
    data.lyrics.lines[1].syllables[0].numChars = 4;
    data.lyrics.lines[2].syllables[0].numChars = 99;
    data.lyrics.lines[3].syllables[1].startTimeMs = -1;
    const api = run(async () => data, { ...spicy(7), ExpiresAt: 1 });
    await flush();
    assert.equal(api.sent[0].source, "spotify");
    assert.deepEqual(api.sent[0].text.split("\n"), [
        "[0,2100](0,800,0)A😀 (800,1300,0)Б",
        "[3000,2100](3000,800,0)A😀 (3800,1300,0)Б",
        "[6000,2100](6000,2100,0)A😀 Б",
        "[9000,2100](9000,2100,0)A😀 Б"
    ]);
});

test("late response from previous track cannot replace the next song", async () => {
    let finish;
    const api = run(url => url.includes("/first?") ? new Promise(resolve => finish = resolve) : Promise.resolve(spotify()));
    api.switch("second");
    await flush();
    finish(spotify());
    await flush();
    assert.deepEqual(api.sent.map(p => p.title), ["second"]);
});

test("HTTP errors retry, late Spicy upgrades Spotify and game restart resends the winner", async () => {
    const api = run(async () => spotify());
    api.response = 503;
    await flush();
    api.response = 204;
    await api.tick();
    api.cache = spicy(7);
    await api.tick();
    await api.tick();
    api.status = 204;
    await api.tick();
    assert.deepEqual(api.sent.map(p => p.source), ["spotify", "spotify", "spicy", "spicy"]);
});

test("ordinary lines remain lines, unsynced data is ignored", async () => {
    const data = spotify();
    data.lyrics.syncType = "LINE_SYNCED";
    for (const line of data.lyrics.lines) delete line.syllables;
    const api = run(async () => data);
    await flush();
    assert.ok(api.sent[0].text.startsWith("[0,2100](0,2100,0)A😀 Б"));
    data.lyrics.syncType = "UNSYNCED";
    api.switch("other");
    await flush();
    assert.equal(api.sent.length, 1);
});

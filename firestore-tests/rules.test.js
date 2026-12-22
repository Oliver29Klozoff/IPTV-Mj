/* Tests for firestore.rules, run against the real rules engine in the Firestore
   emulator. Phase 1 locks down users and codes. Cast, watch party, playback,
   community health, and rewatch notes stay as open as the deployed ruleset, so
   several older cast restrictions are asserted to remain allowed.

   Run from the repo root (needs Java 11+; Android Studio's bundled JBR works):
     JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" \
       firebase emulators:exec --only firestore --project demo-mktv \
       "node firestore-tests/rules.test.js"

   Run this before deploying any change to the rules. The cast restrictions from
   d8b3aa6 are intentionally not enforced in this phase. */
const HOST = 'http://127.0.0.1:8085';
const PROJECT = 'demo-mktv';
const BASE = `${HOST}/v1/projects/${PROJECT}/databases/(default)/documents`;

function b64u(o) { return Buffer.from(JSON.stringify(o)).toString('base64url'); }
function token(uid) {
    const now = Math.floor(Date.now() / 1000);
    return b64u({ alg: 'none', typ: 'JWT' }) + '.' + b64u({
        sub: uid, user_id: uid, iat: now, exp: now + 3600, auth_time: now,
        aud: PROJECT, iss: 'https://securetoken.google.com/' + PROJECT,
        firebase: { sign_in_provider: 'anonymous', identities: {} }
    }) + '.';
}

async function call(method, path, uid, body) {
    const headers = { 'Content-Type': 'application/json' };
    // The emulator treats the exact bearer "owner" as an admin that bypasses rules.
    // A normal uid, including one that happens to be named owner, is a signed-in client.
    if (uid === 'owner') headers.Authorization = 'Bearer owner';
    else if (uid) headers.Authorization = 'Bearer ' + token(uid);
    const r = await fetch(BASE + path, { method, headers, body: body ? JSON.stringify(body) : undefined });
    return r.status;
}

async function readJson(path, uid) {
    const headers = {};
    if (uid === 'owner') headers.Authorization = 'Bearer owner';
    else if (uid) headers.Authorization = 'Bearer ' + token(uid);
    const r = await fetch(BASE + path, { headers });
    return r.json();
}

function value(v) {
    if (v === null) return { nullValue: null };
    if (v instanceof Date) return { timestampValue: v.toISOString() };
    if (Buffer.isBuffer(v)) return { bytesValue: v.toString('base64') };
    if (typeof v === 'boolean') return { booleanValue: v };
    if (typeof v === 'number') return Number.isInteger(v)
        ? { integerValue: String(v) } : { doubleValue: v };
    if (typeof v === 'string') return { stringValue: v };
    if (Array.isArray(v)) return { arrayValue: { values: v.map(value) } };
    const fields = {};
    for (const [k, item] of Object.entries(v)) fields[k] = value(item);
    return { mapValue: { fields } };
}

function doc(fields) {
    const out = {};
    for (const [k, v] of Object.entries(fields)) out[k] = value(v);
    return { fields: out };
}

let pass = 0, fail = 0;
function check(name, got, want) {
    const ok = Array.isArray(want) ? want.includes(got) : got === want;
    if (ok) { pass++; console.log('  ok   ' + name + ' (' + got + ')'); }
    else { fail++; console.log('  FAIL ' + name + ' - got ' + got + ', want ' + want); }
}

// What v8.61 sends (data/watch/WatchWire): the same three fields, with more inside each entry.
const V861 = {
    version: 1, syncedAt: 1790000000000, device: 'SHIELD Android TV',
    favoriteChannelIds: [1], favoriteCategoryIds: ['2'], recentlyWatchedIds: [1], favoriteFolders: [], channelFolders: {}, favoriteOrder: [1],
    vodProgress: {
        _: { p: '0123456789abcdef', u: 'fedcba9876543210' },
        5: { watchedMs: 480000, durationMs: 7200000, x: '1;muvw0e80;shield;b;aado;4aeq0;0;0;1h5ts;4aeq0;0', n: '1a2b3c4d' },
        6: { watchedMs: 0, durationMs: 0, x: '1;muvw0e80;shield;b;0;0;0;0;0;0;0' },
        'x0123456789abcdef:9': { watchedMs: 60000, durationMs: 7200000, x: '1;muvw0e80;shield;;1aa0;4aeq0;0;0;0;0;0' }
    },
    seriesProgress: { 7: { x: '1;0;;;0;0;0;muvw0e80;0;0;0', n: '1a2b3c4d' } },
    episodesWatched: [{ seriesId: 7, season: 1, episode: 2, watchedAt: 0, watchedMs: 60000, durationMs: 1200000, x: '1;muvw0e80;shield;;1aa0;ppq8;0;0;0;0;0' }],
    mergedFavorites: [], mergedFavoriteCategories: [], mergedVodFavorites: [], mergedSeriesFavorites: [],
    hiddenMergedVodCategories: [], hiddenMergedSeriesCategories: []
};

(async () => {
    console.log('v8.61 watch progress goes through the rules as they are:');
    check('create', await call('PATCH', '/users/watcher861aaaa', 'watcher861aaaa', doc(V861)), 200);
    check('update', await call('PATCH', '/users/watcher861aaaa', 'watcher861aaaa', doc({ ...V861, syncedAt: 1790000000001, vodProgress: { ...V861.vodProgress, 5: { watchedMs: 1, durationMs: 2 } } })), 200);
    check('over a library from an older version', await (async () => {
        await call('PATCH', '/users/watcher861bbbb', 'watcher861bbbb', doc({ version: 1, vodProgress: { 5: { watchedMs: 1000, durationMs: 5000 } } }));
        return call('PATCH', '/users/watcher861bbbb', 'watcher861bbbb', doc(V861));
    })(), 200);
    check('and an older version back over it', await call('PATCH', '/users/watcher861bbbb', 'watcher861bbbb', doc({ version: 1, vodProgress: { 5: { watchedMs: 1000, durationMs: 5000 } } })), 200);
    check('the paired device reads it', await call('GET', '/users/watcher861aaaa', 'someoneelse'), 200);
    check('nobody else writes it', await call('PATCH', '/users/watcher861aaaa', 'someoneelse', doc(V861)), 403);

    const fresh = () => ({ createdAt: new Date(), box: null, url: null, title: null });

    console.log('phase 1 cast sessions stay open to a signed-in client:');
    check('collision check on a free code is allowed (404, not 403)',
        await call('GET', '/cast_sessions/free0001', 'tv'), 404);
    check('unauthenticated read refused', await call('GET', '/cast_sessions/free0001', null), 403);
    check('receiver creates a session',
        await call('PATCH', '/cast_sessions/sess0001', 'tv', doc(fresh())), 200);
    check('receiver polls it', await call('GET', '/cast_sessions/sess0001', 'tv'), 200);
    check('a signed-in client can still list cast sessions',
        await call('GET', '/cast_sessions', 'attacker'), 200);
    check('an extra cast field is still allowed',
        await call('PATCH', '/cast_sessions/sess0002', 'tv', doc({ ...fresh(), evil: 'x' })), 200);

    console.log('sending a cast (the phone\'s merge write):');
    const mask = (keys) => '?' + keys.map(k => 'updateMask.fieldPaths=' + k).join('&');
    const send = (box) => doc({ box, senderVersion: '6.61', packSize: 200, updatedAt: new Date() });
    const small = 'a'.repeat(220);
    const withGuide = 'a'.repeat(90578);       /* measured: 200 channels + 3 programmes */
    check('single-channel cast with diagnostics fields',
        await call('PATCH', '/cast_sessions/sess0001' + mask(['box', 'senderVersion', 'packSize', 'updatedAt']),
            'phone', send(small)), 200);
    check('200-channel pack with guide (~90KB)',
        await call('PATCH', '/cast_sessions/sess0001' + mask(['box', 'senderVersion', 'packSize', 'updatedAt']),
            'phone', send(withGuide)), 200);
    check('a large cast box is still allowed',
        await call('PATCH', '/cast_sessions/sess0001' + mask(['box']),
            'phone', doc({ box: 'a'.repeat(950000) })), 200);
    check('an extra field on an existing cast is still allowed',
        await call('PATCH', '/cast_sessions/sess0001' + mask(['evil']), 'phone', doc({ evil: 'x' })), 200);

    console.log('session lifetime:');
    const old = new Date(Date.now() - 13 * 3600 * 1000);
    await call('PATCH', '/cast_sessions/old00001', 'tv', doc({ ...fresh(), createdAt: old }));
    check('a session past 12h is still readable', await call('GET', '/cast_sessions/old00001', 'tv'), 200);
    const mid = new Date(Date.now() - 3 * 3600 * 1000);
    await call('PATCH', '/cast_sessions/mid00001', 'tv', doc({ ...fresh(), createdAt: mid }));
    check('a 3-hour viewing session is still readable', await call('GET', '/cast_sessions/mid00001', 'tv'), 200);
    check('...and still accepts a channel change',
        await call('PATCH', '/cast_sessions/mid00001' + mask(['box', 'senderVersion', 'packSize', 'updatedAt']),
            'phone', send(small)), 200);

    console.log('cleanup and the other deployed collections:');
    check('either end can delete', await call('DELETE', '/cast_sessions/sess0001', 'tv'), 200);
    check('watch parties can still be listed', await call('GET', '/watch_parties', 'tv'), 200);
    check('playback sessions can still be listed', await call('GET', '/playback_sessions', 'tv'), 200);
    check('a community-health event can be written',
        await call('PATCH', '/community_health/hosthash/events/e1', 'tv', doc({ channelName: 'News' })), 200);
    check('community-health events can still be listed',
        await call('GET', '/community_health/hosthash/events', 'tv'), 200);
    check('a community-health parent document stays denied',
        await call('PATCH', '/community_health/hosthash', 'tv', doc({ channelName: 'News' })), 403);
    check('a rewatch note can be written',
        await call('PATCH', '/rewatch_notes/some-title/notes/n1', 'tv', doc({ text: 'hi' })), 200);
    check('rewatch notes can still be listed',
        await call('GET', '/rewatch_notes/some-title/notes', 'tv'), 200);
    check('a rewatch-notes parent document stays denied',
        await call('PATCH', '/rewatch_notes/some-title', 'tv', doc({ text: 'hi' })), 403);

    // Pairing sync. `owner` is the anonymous account whose library it is.
    // `other` is a different account. `sharesPrefix` starts with the same 8
    // characters and must still be unable to take the pairing pointer.
    const owner = 'AbcdefghUSERAAAA';
    const other = 'zzzzzzzzUSERBBBB';
    const sharesPrefix = 'AbcdefghUSERBBBB';
    const library = () => ({
        version: 1,
        syncedAt: Date.now(),
        device: 'Test',
        favoriteChannelIds: [10, 20],
        favoriteCategoryIds: ['news'],
        recentlyWatchedIds: [10],
        favoriteFolders: ['Sports'],
        channelFolders: { '10': 'Sports' },
        favoriteOrder: [10, 20],
        vodProgress: { '5': { watchedMs: 1000, durationMs: 5000 } },
        seriesProgress: {},
        episodesWatched: [{ seriesId: 1, season: 1, episode: 2, watchedAt: 1, watchedMs: 0, durationMs: 0 }],
        mergedFavorites: [{ serverUrl: 'http://provider.example', streamId: 7, folderName: null }],
        mergedFavoriteCategories: [],
        mergedVodFavorites: [],
        mergedSeriesFavorites: [],
        hiddenMergedVodCategories: [],
        hiddenMergedSeriesCategories: []
    });

    console.log('user library:');
    check('signed-out user cannot read a library', await call('GET', '/users/' + owner, null), 403);
    check('owner can store the sync payload', await call('PATCH', '/users/' + owner, owner, doc(library())), 200);
    check('owner can read their own library', await call('GET', '/users/' + owner, owner), 200);
    check('owner can refresh that payload', await call('PATCH', '/users/' + owner, owner, doc(library())), 200);
    check('the paired device can read it', await call('GET', '/users/' + owner, other), 200);
    check('another account cannot overwrite it',
        await call('PATCH', '/users/' + owner, other, doc(library())), 403);
    check('nobody can list libraries', await call('GET', '/users', other), 403);
    check('owner cannot add premium',
        await call('PATCH', '/users/' + owner, owner, doc({ ...library(), premium: true })), 403);
    check('owner cannot add an expiry',
        await call('PATCH', '/users/' + owner, owner, doc({ ...library(), expiresAt: 4102444800000 })), 403);
    check('owner cannot add admin',
        await call('PATCH', '/users/' + owner, owner, doc({ ...library(), admin: true })), 403);
    check('owner cannot add a device limit',
        await call('PATCH', '/users/' + owner, owner, doc({ ...library(), deviceLimit: 99 })), 403);
    check('a string version is rejected',
        await call('PATCH', '/users/' + owner, owner, doc({ ...library(), version: '1' })), 403);
    check('a new library cannot be created with premium',
        await call('PATCH', '/users/PremiumUserAAAAAA', 'PremiumUserAAAAAA',
            doc({ ...library(), premium: true })), 403);
    check('another account cannot create someone else\'s library',
        await call('PATCH', '/users/NotTheirUSERBBBB', other, doc(library())), 403);
    check('a syncedAt of zero is rejected',
        await call('PATCH', '/users/' + owner, owner, doc({ ...library(), syncedAt: 0 })), 403);
    check('a device name past the cap is rejected',
        await call('PATCH', '/users/' + owner, owner, doc({ ...library(), device: 'x'.repeat(121) })), 403);
    check('another account cannot delete the library',
        await call('DELETE', '/users/' + owner, other), 403);

    // v7.24 merges the approved fields and leaves anything already on the document.
    // The next release replaces the document and thereby drops the legacy key.
    const libraryKeys = Object.keys(library());
    check('emulator admin can leave a legacy field on a library',
        await call('PATCH', '/users/' + owner, 'owner', doc({ ...library(), legacyNote: 'keep', premium: true })), 200);
    check('a v7.24 merge of one approved field keeps the legacy field',
        await call('PATCH', '/users/' + owner + mask(['device']), owner, doc({ device: 'Phone' })), 200);
    const afterMerge = await readJson('/users/' + owner, owner);
    check('the legacy field is still stored',
        afterMerge.fields && afterMerge.fields.legacyNote && afterMerge.fields.legacyNote.stringValue === 'keep' ? 200 : 0,
        200);
    check('a v7.24 merge of the whole library keeps the legacy field',
        await call('PATCH', '/users/' + owner + mask(libraryKeys), owner, doc(library())), 200);
    check('the legacy field cannot be changed',
        await call('PATCH', '/users/' + owner + mask(['legacyNote']), owner, doc({ legacyNote: 'changed' })), 403);
    check('the legacy premium flag cannot be changed',
        await call('PATCH', '/users/' + owner + mask(['premium']), owner, doc({ premium: false })), 403);
    check('a new unknown field cannot be added',
        await call('PATCH', '/users/' + owner + mask(['admin']), owner, doc({ admin: true })), 403);
    check('another account cannot modify a library that has a legacy field',
        await call('PATCH', '/users/' + owner + mask(['device']), other, doc({ device: 'Stolen' })), 403);
    check('an oversized device is rejected while a legacy field remains',
        await call('PATCH', '/users/' + owner + mask(['device']), owner, doc({ device: 'x'.repeat(121) })), 403);
    check('a string version is rejected while a legacy field remains',
        await call('PATCH', '/users/' + owner + mask(['version']), owner, doc({ version: '1' })), 403);
    const afterInvalid = await readJson('/users/' + owner, owner);
    check('a rejected write leaves the legacy field untouched',
        afterInvalid.fields && afterInvalid.fields.legacyNote && afterInvalid.fields.legacyNote.stringValue === 'keep'
            && afterInvalid.fields.device && afterInvalid.fields.device.stringValue === 'Test' ? 200 : 0,
        200);
    check('a full replace clears the legacy field',
        await call('PATCH', '/users/' + owner, owner, doc(library())), 200);
    const afterReplace = await readJson('/users/' + owner, owner);
    check('the legacy field is gone after replace',
        afterReplace.fields && afterReplace.fields.legacyNote ? 0 : 200, 200);

    console.log('pairing codes:');
    check('signed-out client cannot read a code', await call('GET', '/codes/abcdefgh', null), 403);
    check('a missing pairing code is not found', await call('GET', '/codes/nosuchcd', other), 404);
    check('nobody can list codes', await call('GET', '/codes', other), 403);
    check('another account cannot publish this prefix',
        await call('PATCH', '/codes/abcdefgh', other, doc({ uid: other })), 403);
    check('owner can publish the pointer',
        await call('PATCH', '/codes/abcdefgh', owner, doc({ uid: owner })), 200);
    check('the other device can resolve it', await call('GET', '/codes/abcdefgh', other), 200);
    check('another account cannot retarget it',
        await call('PATCH', '/codes/abcdefgh', other, doc({ uid: other })), 403);
    check('a second account with the same prefix cannot take it',
        await call('PATCH', '/codes/abcdefgh', sharesPrefix, doc({ uid: sharesPrefix })), 403);
    check('owner can publish the same pointer again',
        await call('PATCH', '/codes/abcdefgh', owner, doc({ uid: owner })), 200);
    check('owner cannot attach an expiry',
        await call('PATCH', '/codes/abcdefgh', owner, doc({ uid: owner, expiresAt: '2099' })), 403);
    check('nobody can delete a code', await call('DELETE', '/codes/abcdefgh', owner), 403);
    check('nobody else can delete it either', await call('DELETE', '/codes/abcdefgh', other), 403);

    // There is no used/redeemedBy/expiry field. The same pointer can be published
    // again by its owner. A second account that shares the prefix cannot.
    const first = 'CollisionUSERONE';
    const second = 'CollisionUSERTWO';
    check('the first account with a shared prefix can publish it',
        await call('PATCH', '/codes/collisio', first, doc({ uid: first })), 200);
    check('the other account with that prefix cannot take it over',
        await call('PATCH', '/codes/collisio', second, doc({ uid: second })), 403);
    check('the first account can publish it again',
        await call('PATCH', '/codes/collisio', first, doc({ uid: first })), 200);

    const seeded = await call('PATCH', '/codes/poisoned', 'owner', doc({ uid: 'not-the-prefix-owner' }));
    check('emulator admin can seed a poisoned pointer', seeded, 200);
    check('the real prefix owner can take a poisoned pointer back',
        await call('PATCH', '/codes/poisoned', 'poisonedUSERAAAA', doc({ uid: 'poisonedUSERAAAA' })), 200);

    check('the owner cannot delete their library', await call('DELETE', '/users/' + owner, owner), 403);

    console.log('My Channels mailbox:');
    const box = 'ab'.repeat(32);
    const item = (id) => '/mailboxes/' + box + '/items/' + id;
    const id1 = '0123456789abcdef'.repeat(2);
    const id2 = 'fedcba9876543210'.repeat(2);
    const soon = () => new Date(Date.now() + 7 * 24 * 3600 * 1000);
    const mail = (extra = {}) => doc({ v: 1, n: 'a1'.repeat(12), c: 'b2'.repeat(400), at: Date.now(), exp: soon(), ...extra });
    check('a phone leaves a locked channel', await call('PATCH', item(id1), 'phone', mail()), 200);
    check('signed out cannot leave one', await call('PATCH', item(id2), null, mail()), 403);
    check('an extra field is refused', await call('PATCH', item(id2), 'phone', mail({ name: 'x' })), 403);
    check('a missing field is refused', await call('PATCH', item(id2), 'phone',
        doc({ v: 1, n: 'a1'.repeat(12), c: 'b2'.repeat(400), at: Date.now() })), 403);
    check('a box name that is not a 64-hex digest is refused',
        await call('PATCH', '/mailboxes/tv-living-room/items/' + id2, 'phone', mail()), 403);
    check('an item id that is not 32 hex is refused', await call('PATCH', item('hello'), 'phone', mail()), 403);
    check('an expiry past 8 days is refused', await call('PATCH', item(id2), 'phone',
        mail({ exp: new Date(Date.now() + 9 * 24 * 3600 * 1000) })), 403);
    check('an expiry in the past is refused', await call('PATCH', item(id2), 'phone',
        mail({ exp: new Date(Date.now() - 1000) })), 403);
    check('a blob over 900,000 characters is refused', await call('PATCH', item(id2), 'phone',
        mail({ c: 'c'.repeat(900002) })), 403);
    check('a ~400 KB channel fits', await call('PATCH', item(id2), 'phone', mail({ c: 'd'.repeat(800032) })), 200);
    check('an item cannot be changed', await call('PATCH', item(id1), 'phone', mail()), 403);
    check('the TV lists its box', await call('GET', '/mailboxes/' + box + '/items?pageSize=20', 'tv'), 200);
    check('a box name that is not a digest cannot be listed', await call('GET', '/mailboxes/tv-living-room/items?pageSize=20', 'tv'), 403);
    check('signed out cannot list', await call('GET', '/mailboxes/' + box + '/items?pageSize=20', null), 403);
    check('no listing across every box', await call('POST', ':runQuery', 'attacker',
        { structuredQuery: { from: [{ collectionId: 'items', allDescendants: true }], limit: 20 } }), 403);
    check('the TV deletes what it added', await call('DELETE', item(id1), 'tv'), 200);
    check('signed out cannot delete', await call('DELETE', item(id2), null), 403);

    console.log('Device Center health summaries and messages (v8.48, existing mailbox rules):');
    const hbox = 'ef'.repeat(32);
    const hid = '89abcdef01234567'.repeat(2);
    const health = '/mailboxes/' + hbox + '/items/' + hid;
    const summaryDoc = () => doc({ v: 1, n: 'a1'.repeat(12), c: 'b2'.repeat(1500), at: Date.now(), exp: new Date(Date.now() + 8 * 24 * 3600 * 1000 - 60000) });
    check('a device leaves its health summary', await call('PATCH', health, 'tv', summaryDoc()), 200);
    check('a summary cannot be overwritten in place (replay or tamper)', await call('PATCH', health, 'stranger', summaryDoc()), 403);
    check('the device replaces it: delete the old one', await call('DELETE', health, 'tv'), 200);
    check('the device replaces it: add the new one', await call('PATCH', health, 'tv', summaryDoc()), 200);
    check('the helper reads the latest summary', await call('GET', health, 'helper'), 200);
    check('signed out cannot read a summary', await call('GET', health, null), 403);
    check('a summary kept past 8 days is refused', await call('PATCH', '/mailboxes/' + hbox + '/items/' + id1, 'tv',
        doc({ v: 1, n: 'a1'.repeat(12), c: 'b2'.repeat(100), at: Date.now(), exp: new Date(Date.now() + 9 * 24 * 3600 * 1000) })), 403);
    check('a helper request waits in the person box', await call('PATCH', '/mailboxes/' + 'fa'.repeat(32) + '/items/' + id2, 'helper', mail({ c: 'c3'.repeat(80) })), 200);
    check('no listing of every Device Center box', await call('POST', ':runQuery', 'attacker',
        { structuredQuery: { from: [{ collectionId: 'items', allDescendants: true }], limit: 20 } }), 403);

    console.log('Family Support trusted helper calls:');
    const inbox = 'cd'.repeat(32);
    const ring = (id) => '/support_rings/' + inbox + '/r/' + id;
    const ringDoc = (extra = {}) => doc({ n: 'a1'.repeat(12), c: 'b2'.repeat(90), at: Date.now(),
        exp: new Date(Date.now() + 10 * 60 * 1000), ...extra });
    check('a person calls their helper', await call('PATCH', ring(id1), 'person', ringDoc()), 200);
    check('signed out cannot call', await call('PATCH', ring(id2), null, ringDoc()), 403);
    check('an extra field in a call is refused', await call('PATCH', ring(id2), 'person', ringDoc({ code: '123456789' })), 403);
    check('a call box that is not 64 hex is refused', await call('PATCH', '/support_rings/mike/r/' + id2, 'person', ringDoc()), 403);
    check('a call id that is not 32 hex is refused', await call('PATCH', '/support_rings/' + inbox + '/r/hello', 'person', ringDoc()), 403);
    check('a call that lasts past 11 minutes is refused', await call('PATCH', ring(id2), 'person',
        ringDoc({ exp: new Date(Date.now() + 12 * 60 * 1000) })), 403);
    check('an expired call is refused', await call('PATCH', ring(id2), 'person', ringDoc({ exp: new Date(Date.now() - 1000) })), 403);
    check('a big call is refused', await call('PATCH', ring(id2), 'person', ringDoc({ c: 'c'.repeat(4002) })), 403);
    check('a call cannot be changed', await call('PATCH', ring(id1), 'person', ringDoc()), 403);
    check('the helper lists their calls', await call('GET', '/support_rings/' + inbox + '/r?pageSize=20', 'helper'), 200);
    check('a call box that is not a digest cannot be listed', await call('GET', '/support_rings/mike/r?pageSize=20', 'helper'), 403);
    check('signed out cannot list calls', await call('GET', '/support_rings/' + inbox + '/r?pageSize=20', null), 403);
    check('no listing across every call box', await call('POST', ':runQuery', 'attacker',
        { structuredQuery: { from: [{ collectionId: 'r', allDescendants: true }], limit: 20 } }), 403);
    check('the helper clears a call', await call('DELETE', ring(id1), 'helper'), 200);

    console.log('Family Support sessions:');
    const tag = (uid) => require('crypto').createHash('sha256').update(uid).digest('hex');
    const sha = (t) => require('crypto').createHash('sha256').update(t).digest('hex');
    const sid = sha('support-code-123456789');
    const sid2 = sha('support-code-987654321');
    const S = (id) => '/support_sessions/' + id;
    const M = (id, mid) => S(id) + '/m/' + mid;
    const key = (c) => '04' + c.repeat(128);
    const mins = (m) => new Date(Date.now() + m * 60000);
    const smask = (...f) => '?' + f.map(x => 'updateMask.fieldPaths=' + x).join('&');
    const open = (extra = {}) => doc({ v: 1, o: tag('granny'), rk: key('a'), st: 'open', exp: mins(10), ...extra });
    check('the person who needs help opens a session', await call('PATCH', S(sid), 'granny', open()), 200);
    check('signed out cannot open one', await call('PATCH', S(sid2), null, open()), 403);
    check('owner must be your own hashed id', await call('PATCH', S(sid2), 'granny', open({ o: tag('mallory') })), 403);
    check('the raw id is refused as owner', await call('PATCH', S(sid2), 'granny', open({ o: 'granny' })), 403);
    check('a code open longer than 15 minutes is refused', await call('PATCH', S(sid2), 'granny', open({ exp: mins(30) })), 403);
    check('a session cannot start live', await call('PATCH', S(sid2), 'granny', open({ st: 'live' })), 403);
    check('an extra field is refused', await call('PATCH', S(sid2), 'granny', open({ name: 'Granny' })), 403);
    check('a session id that is not 64 hex is refused', await call('PATCH', S('123456789'), 'granny', open()), 403);
    check('a bad public key is refused', await call('PATCH', S(sid2), 'granny', open({ rk: 'zz' })), 403);
    check('an open session cannot be taken over by another device', await call('PATCH', S(sid), 'mallory',
        doc({ v: 1, o: tag('mallory'), rk: key('b'), st: 'open', exp: mins(10) })), 403);
    check('anyone signed in can look up a code', await call('GET', S(sid), 'mike'), 200);
    check('signed out cannot look up a code', await call('GET', S(sid), null), 403);
    check('sessions cannot be listed', await call('GET', '/support_sessions?pageSize=5', 'mike'), 403);
    check('no listing of messages across sessions', await call('POST', ':runQuery', 'mallory',
        { structuredQuery: { from: [{ collectionId: 'm', allDescendants: true }], limit: 20 } }), 403);

    const claim = (uid, extra = {}) => doc({ st: 'asked', h: tag(uid), hk: key('c'), hn: 'ab'.repeat(40), exp: mins(4), ...extra });
    const claimMask = smask('st', 'h', 'hk', 'hn', 'exp');
    check('the helper cannot skip the question and go live', await call('PATCH', S(sid) + claimMask, 'mike',
        claim('mike', { st: 'live' })), 403);
    check('the helper must name themselves by their own hashed id', await call('PATCH', S(sid) + claimMask, 'mike',
        claim('mallory')), 403);
    check('the owner cannot claim their own session', await call('PATCH', S(sid) + claimMask, 'granny', claim('granny')), 403);
    check('a claim cannot stretch the wait past 8 minutes', await call('PATCH', S(sid) + claimMask, 'mike',
        claim('mike', { exp: mins(20) })), 403);
    check('a claim cannot change the owner key', await call('PATCH', S(sid) + smask('st', 'h', 'hk', 'hn', 'exp', 'rk'), 'mike',
        doc({ st: 'asked', h: tag('mike'), hk: key('c'), hn: 'ab'.repeat(40), exp: mins(4), rk: key('d') })), 403);
    check('the helper claims the code once', await call('PATCH', S(sid) + claimMask, 'mike', claim('mike')), 200);
    check('a second helper cannot claim it (no replay)', await call('PATCH', S(sid) + claimMask, 'mallory', claim('mallory')), 403);
    check('the helper cannot approve themselves', await call('PATCH', S(sid) + smask('st', 'exp'), 'mike',
        doc({ st: 'live', exp: mins(60) })), 403);

    const msg = (f, extra = {}) => doc({ f, q: 1, n: 'a1'.repeat(12), c: 'b2'.repeat(40), at: Date.now(), exp: mins(3), ...extra });
    const mid1 = '0123456789abcdef'.repeat(2), mid2 = 'fedcba9876543210'.repeat(2), mid3 = 'aaaabbbbccccdddd'.repeat(2);
    check('no messages before the person allows it', await call('PATCH', M(sid, mid1), 'mike', msg('h')), 403);
    check('a live session cannot last past 66 minutes', await call('PATCH', S(sid) + smask('st', 'exp'), 'granny',
        doc({ st: 'live', exp: mins(90) })), 403);
    check('the person allows help', await call('PATCH', S(sid) + smask('st', 'exp'), 'granny', doc({ st: 'live', exp: mins(60) })), 200);
    check('the helper sends a locked message', await call('PATCH', M(sid, mid1), 'mike', msg('h')), 200);
    check('the person sends a locked message', await call('PATCH', M(sid, mid2), 'granny', msg('r')), 200);
    check('the helper cannot pose as the person', await call('PATCH', M(sid, mid3), 'mike', msg('r')), 403);
    check('an outsider cannot send', await call('PATCH', M(sid, mid3), 'mallory', msg('h')), 403);
    check('a message cannot outlive its session', await call('PATCH', M(sid, mid3), 'mike', msg('h', { exp: mins(120) })), 403);
    check('a message with an extra field is refused', await call('PATCH', M(sid, mid3), 'mike', msg('h', { text: 'hi' })), 403);
    check('a message id that is not 32 hex is refused', await call('PATCH', M(sid, 'hello'), 'mike', msg('h')), 403);
    check('a message over 40,000 characters is refused', await call('PATCH', M(sid, mid3), 'mike', msg('h', { c: 'b'.repeat(40002) })), 403);
    check('messages cannot be changed', await call('PATCH', M(sid, mid1), 'mike', msg('h')), 403);
    check('the person lists the messages', await call('GET', S(sid) + '/m?pageSize=20', 'granny'), 200);
    check('the helper lists the messages', await call('GET', S(sid) + '/m?pageSize=20', 'mike'), 200);
    check('an outsider cannot list them', await call('GET', S(sid) + '/m?pageSize=20', 'mallory'), 403);
    check('an outsider cannot read one', await call('GET', M(sid, mid1), 'mallory'), 403);
    check('an outsider cannot delete one', await call('DELETE', M(sid, mid1), 'mallory'), 403);
    check('an outsider cannot end the session', await call('PATCH', S(sid) + smask('st'), 'mallory', doc({ st: 'closed' })), 403);
    check('the helper cannot extend the session', await call('PATCH', S(sid) + smask('exp'), 'mike', doc({ exp: mins(60) })), 403);
    check('the person reads and deletes a message', await call('DELETE', M(sid, mid1), 'granny'), 200);

    const P = (id, pid = 'r') => S(id) + '/p/' + pid;
    const pic = (extra = {}) => doc({ q: 1, n: 'a1'.repeat(12), c: Buffer.alloc(5000, 7), at: Date.now(), exp: mins(3), ...extra });
    check('the person sends a locked picture of their screen', await call('PATCH', P(sid), 'granny', pic()), 200);
    check('the person writes the next picture over it', await call('PATCH', P(sid), 'granny', pic({ q: 2 })), 200);
    check('the helper cannot send a picture', await call('PATCH', P(sid), 'mike', pic({ q: 3 })), 403);
    check('an outsider cannot send a picture', await call('PATCH', P(sid), 'mallory', pic({ q: 3 })), 403);
    check('only the one picture document exists', await call('PATCH', P(sid, 'h'), 'granny', pic()), 403);
    check('a picture must be bytes', await call('PATCH', P(sid), 'granny', pic({ c: 'b2'.repeat(40) })), 403);
    check('a picture over 300,000 bytes is refused', await call('PATCH', P(sid), 'granny', pic({ c: Buffer.alloc(300001, 7) })), 403);
    check('a picture with an extra field is refused', await call('PATCH', P(sid), 'granny', pic({ w: 640 })), 403);
    check('a picture cannot outlive its session', await call('PATCH', P(sid), 'granny', pic({ exp: mins(120) })), 403);
    check('the helper reads the picture', await call('GET', P(sid), 'mike'), 200);
    check('an outsider cannot read the picture', await call('GET', P(sid), 'mallory'), 403);
    check('pictures cannot be listed', await call('GET', S(sid) + '/p?pageSize=5', 'mike'), 403);
    check('no listing of pictures across sessions', await call('POST', ':runQuery', 'mallory',
        { structuredQuery: { from: [{ collectionId: 'p', allDescendants: true }], limit: 20 } }), 403);
    check('an outsider cannot delete the picture', await call('DELETE', P(sid), 'mallory'), 403);
    check('the helper ends the session', await call('PATCH', S(sid) + smask('st'), 'mike', doc({ st: 'closed' })), 200);
    check('no messages after it ends', await call('PATCH', M(sid, mid3), 'granny', msg('r')), 403);
    check('no pictures after it ends', await call('PATCH', P(sid), 'granny', pic({ q: 5 })), 403);
    check('the person deletes the picture', await call('DELETE', P(sid), 'granny'), 200);
    check('an ended session cannot be reopened', await call('PATCH', S(sid) + smask('st', 'exp'), 'granny', doc({ st: 'live', exp: mins(60) })), 403);
    check('the helper cannot delete the session', await call('DELETE', S(sid), 'mike'), 403);
    check('the person deletes the session', await call('DELETE', S(sid), 'granny'), 200);

    check('a declined session: the person opens another', await call('PATCH', S(sid2), 'granny', open()), 200);
    check('the person can end it before anyone asks', await call('PATCH', S(sid2) + smask('st'), 'granny', doc({ st: 'closed' })), 200);
    check('a closed code cannot be claimed', await call('PATCH', S(sid2) + claimMask, 'mike', claim('mike')), 403);
    // An expired session (written by the admin bearer, which skips rules).
    const sid3 = sha('support-code-555555555');
    await call('PATCH', S(sid3), 'owner', doc({ v: 1, o: tag('granny'), rk: key('a'), st: 'open', exp: new Date(Date.now() - 60000) }));
    check('an expired code cannot be claimed', await call('PATCH', S(sid3) + claimMask, 'mike', claim('mike')), 403);
    check('an expired code can be reused by a new session', await call('PATCH', S(sid3), 'nana', doc({ v: 1, o: tag('nana'), rk: key('e'), st: 'open', exp: mins(10) })), 200);
    const sid4 = sha('support-code-444444444');
    await call('PATCH', S(sid4), 'owner', doc({ v: 1, o: tag('granny'), rk: key('a'), st: 'live', h: tag('mike'), hk: key('c'), hn: 'ab'.repeat(40), exp: new Date(Date.now() - 60000) }));
    check('no messages once a session has run out', await call('PATCH', M(sid4, mid1), 'mike', msg('h', { exp: new Date(Date.now() - 1000) })), 403);
    check('anyone may clear away an expired session', await call('DELETE', S(sid4), 'mallory'), 200);

    console.log('\n' + pass + ' passed, ' + fail + ' failed');
    process.exit(fail ? 1 : 0);
})().catch(e => { console.error(e); process.exit(2); });

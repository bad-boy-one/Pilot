const {test} = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const script = fs.readFileSync(path.join(__dirname, '../../main/assets/catalog-cache.js'), 'utf8');
const minute = 60000;

test('clearing during a request keeps its late reply out of the new cache', async () => {
    const replies = [];
    const {app} = session(() => new Promise(resolve => replies.push(resolve)));
    const args = {source:'MISSAV'};
    const first = app.cachedList(args);
    vm.runInContext('listCache.clear()', app);
    const next = app.cachedList(args);
    replies[0]({items:['old']});
    await first.job;
    assert.equal(vm.runInContext('listCache.count()', app), 0);
    assert.equal(app.cachedList(args), next);
    replies[1]({items:['new']});
    await next.job;
    assert.equal(app.cachedList(args).data.items[0], 'new');
});

function session(load = () => ({items:[]}), disk) {
    const calls = [];
    let now = new Date(2026, 0, 10, 23, 59).getTime();
    const app = vm.createContext({
        indexedDB:disk && {}, disk, rememberFavoriteClassification() {},
        Date:class extends Date {
            constructor() { super(now); }
            static now() { return now; }
        },
        request:async (method, args) => {
            calls.push({method, args});
            return load(method, args);
        }
    });
    vm.runInContext(script, app);
    if (disk) vm.runInContext('Object.assign(catalogDisk, disk)', app);
    return {app, calls, advance:ms => now += ms};
}

function storage() {
    const stores = {};
    return {
        async read(name, keys) {
            const rows = stores[name] || new Map();
            return new Map(keys.filter(key => rows.has(key)).map(key => [key, structuredClone(rows.get(key))]));
        },
        async put(name, key, data, time) {
            (stores[name] ||= new Map()).set(key, {time, data:structuredClone(data)});
        },
        async clear(names) { for (const name of names) delete stores[name]; }
    };
}

test('cold lists and details preview stale disk data, survive offline and retry without renewing age', async () => {
    for (const [method, args, minutes] of [
        ['cachedList', {source:'JABLE'}, 30],
        ['cachedList', {source:'AV123', actress:'person'}, 360],
        ['cachedDetail', {source:'MISSAV', url:'work'}, 1440]
    ]) {
        const disk = storage();
        const first = session(() => ({title:'old'}), disk);
        await first.app[method](args).job;
        const warm = session(undefined, disk);
        warm.advance(minutes * minute - 1);
        assert.equal((await warm.app[method](args).job).title, 'old');
        assert.equal(warm.calls.length, 0);
        const next = session(() => {
            if (next.calls.length === 1) throw Error('offline');
            return {title:'fresh'};
        }, disk);
        next.advance(minutes * minute);
        const entry = next.app[method](args);
        let preview;
        entry.onPreview = () => { preview = entry.data.title; };
        assert.equal(next.app[method](args), entry);
        assert.equal((await entry.job).title, 'old');
        assert.equal(preview, 'old');
        assert.equal(entry.offline, true);
        next.advance(minute - 1);
        assert.equal(next.app[method](args), entry);
        next.advance(1);
        const refresh = next.app[method](args);
        assert.equal(refresh.data.title, 'old');
        assert.equal((await refresh.job).title, 'fresh');
        assert.equal(next.calls.length, 2);
    }
});

test('AV123 classifications outlive details, retain false, ignore unknown and expire after 180 days', async () => {
    const disk = storage();
    const first = session((method, row) => ({...row, uncensored:{a:true,b:false}[row.url]}), disk);
    const urls = ['a','b','c'];
    for (const url of urls) await first.app.cachedDetail({source:'AV123',url}).job;
    await first.app.cachedDetail({source:'JABLE',url:'a'}).job;
    await disk.clear(['details']);
    const next = session(undefined, disk);
    next.advance(180 * 1440 * minute - 1);
    assert.deepEqual(Object.fromEntries(await next.app.readClassifications(urls)), {a:true,b:false});
    next.advance(1);
    assert.equal((await next.app.readClassifications(urls)).size, 0);
    assert.equal(next.calls.length, 0);
});

test('late detail replies cannot refill cleared disk caches', async () => {
    const disk = storage();
    let reply;
    const first = session(() => new Promise(resolve => { reply = resolve; }), disk);
    const row = {source:'AV123', url:'a'};
    const detail = first.app.cachedDetail(row);
    await new Promise(resolve => setImmediate(resolve));
    vm.runInContext('detailCache.clear()', first.app);
    reply({...row,uncensored:true});
    await detail.job;
    const next = session(undefined, disk);
    assert.equal((await next.app.readClassifications(['a'])).size, 0);
    await next.app.cachedDetail(row).job;
    assert.equal(next.calls.length, 1);
});

test('unavailable persistent storage does not break network or memory reuse', async () => {
    const fail = async () => { throw Error('full'); };
    const {app, calls} = session(() => ({items:[1]}), {read:fail, put:fail});
    const entry = app.cachedList({source:'AV123'});
    assert.equal((await entry.job).items[0], 1);
    assert.equal(app.cachedList({source:'AV123'}), entry);
    assert.equal(calls.length, 1);
});

test('bad.news hot feed ignores chronological pages and reuses fresh hot pages', async () => {
    const disk = storage();
    const args = {source:'BADNEWS', page:2};
    const oldKey = JSON.stringify(['BADNEWS', '', '', '', 2, '']);
    const first = session(() => ({items:['hot']}), disk);
    await disk.put('home', oldKey, {items:['chronological']}, first.app.Date.now());
    assert.equal((await first.app.cachedList(args).job).items[0], 'hot');
    assert.equal(first.calls[0].args.source, 'BADNEWS');
    const next = session(undefined, disk);
    assert.equal((await next.app.cachedList(args).job).items[0], 'hot');
    assert.equal(next.calls.length, 0);
});

test('lists share equivalent requests and isolate sources, queries, profiles, periods and pages', async () => {
    const {app, calls} = session();
    const args = {source:'MISSAV'};
    const list = extra => app.cachedList({...args, ...extra}).job;
    await Promise.all([list({}), list({page:1, q:'', period:''})]);
    for (const extra of [{source:'JABLE'}, {page:2}, {q:'one'}, {q:'two'}, {actress:'one'},
        {actress:'two'}, {actress:'one',page:2}, {period:'daily'}, {period:'weekly'}]) {
        await list(extra);
        await list(extra);
    }
    assert.equal(calls.length, 10);
});

test('list and detail lifetimes start at completion and hits do not extend them', async () => {
    for (const [method, args, minutes] of [
        ['cachedList', {source:'JABLE'}, 30],
        ['cachedList', {source:'MISSAV', q:'query'}, 30],
        ['cachedList', {source:'AV123', actress:'profile'}, 360],
        ['cachedDetail', {source:'MISSAV',url:'work'}, 1440],
        ['cachedDetail', {source:'JAVDB',url:'work'}, 1440]
    ]) {
        const {app, calls, advance} = session();
        const first = app[method](args);
        advance(minutes * minute);
        assert.equal(app[method](args), first);
        await first.job;
        advance(minutes * minute - 1);
        assert.equal(app[method](args).data, first.data);
        advance(1);
        await app[method](args).job;
        assert.equal(calls.length, 2);
    }
});

test('rankings turn over at local midnight and retry stale native results after one minute', async () => {
    const {app, calls, advance} = session(() => calls.length === 2 ? {items:[],cachedDay:'yesterday'} : {items:[]});
    const args = {source:'JAVDB', period:'weekly'};
    await app.cachedList(args).job;
    advance(minute - 1);
    await app.cachedList(args).job;
    assert.equal(calls.length, 1);
    advance(1);
    assert.ok((await app.cachedList(args).job).cachedDay);
    advance(minute);
    assert.equal((await app.cachedList(args).job).cachedDay, undefined);
    assert.equal(calls.length, 3);
});

test('failed requests can be retried immediately and detail identity ignores display metadata', async () => {
    for (const method of ['cachedList','cachedDetail']) {
        const {app,calls} = session(() => {
            if (calls.length === 1) throw Error('503');
            return {items:[]};
        });
        const args = {source:'MISSAV',url:'work'};
        await assert.rejects(app[method](args).job, /503/);
        await app[method](args).job;
        await app[method]({...args, title:'updated'}).job;
        await app[method]({...args, source:'JABLE'}).job;
        assert.equal(calls.length, 3);
    }
});

test('LRU eviction preserves pending requests and recently reused results', async () => {
    let finish;
    const {app,calls} = session((method,args) => args.page === 99
        ? new Promise(resolve => { finish = resolve; }) : {items:[]});
    const list = page => app.cachedList({source:'JABLE',page});
    const pending = list(99);
    for (let page = 1; page <= 48; page++) await list(page).job;
    const first = list(1);
    await list(49).job;
    assert.equal(list(99), pending);
    assert.equal(list(1), first);
    await list(2).job;
    assert.equal(calls.length, 51);
    finish({items:[]});
    await pending.job;
});

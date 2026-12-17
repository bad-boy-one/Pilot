'use strict';

const minute = 60000, dayMs = 1440 * minute;
const diskLimits = {home:128, search:128, actress:128, details:1000, classifications:50000};

// Each store and its payload byte count are updated in the same transaction.
function openCatalogStorage() {
    let opening;
    function database() {
        if (!opening) opening = new Promise((resolve, reject) => {
            const req = indexedDB.open('pilot-catalog', 1);
            req.onupgradeneeded = () => {
                req.result.createObjectStore('usage');
                for (const name of Object.keys(diskLimits))
                    req.result.createObjectStore(name).createIndex('time', 'time');
            };
            req.onsuccess = () => {
                const db = req.result;
                db.onversionchange = () => { db.close(); opening = null; };
                db.onclose = () => { opening = null; };
                resolve(db);
            };
            req.onerror = () => reject(req.error);
        }).catch(error => { opening = null; throw error; });
        return opening;
    }
    async function transaction(names, mode, run) {
        const db = await database();
        return new Promise((resolve, reject) => {
            const tx = db.transaction(names, mode);
            tx.onabort = () => reject(tx.error || Error('缓存操作失败'));
            const result = run(tx);
            tx.oncomplete = () => resolve(result);
        });
    }
    function read(name, keys) {
        return transaction([name], 'readonly', tx => {
            const store = tx.objectStore(name), rows = new Map();
            for (const key of keys) {
                const req = store.get(key);
                req.onsuccess = () => { if (req.result) rows.set(key, req.result); };
            }
            return rows;
        });
    }
    function put(name, key, data, time) {
        const bytes = new TextEncoder().encode(key + JSON.stringify(data)).length;
        if (bytes > 512 * 1024) return;
        return transaction([name, 'usage'], 'readwrite', tx => {
            const store = tx.objectStore(name), usage = tx.objectStore('usage');
            const old = store.get(key), stats = usage.get(name);
            stats.onsuccess = () => {
                const total = stats.result || {count:0, bytes:0};
                total.bytes += bytes - (old.result?.bytes || 0);
                if (!old.result) total.count++;
                store.put({time, data, bytes}, key);
                if (total.count <= diskLimits[name]) {
                    usage.put(total, name);
                    return;
                }
                const oldest = store.index('time').openCursor();
                oldest.onsuccess = () => {
                    const cursor = oldest.result;
                    total.bytes -= cursor.value.bytes;
                    total.count--;
                    cursor.delete();
                    usage.put(total, name);
                };
            };
        });
    }
    function clear(names) {
        return transaction([...names, 'usage'], 'readwrite', tx => {
            for (const name of names) {
                tx.objectStore(name).clear();
                tx.objectStore('usage').delete(name);
            }
        });
    }
    function usage() {
        return transaction(['usage'], 'readonly', tx => {
            const totals = {};
            for (const name of Object.keys(diskLimits)) {
                const req = tx.objectStore('usage').get(name);
                req.onsuccess = () => { totals[name] = req.result || {count:0, bytes:0}; };
            }
            return totals;
        });
    }
    return {read, put, clear, usage};
}

const catalogDisk = typeof indexedDB === 'undefined' ? null : openCatalogStorage();
let classificationGeneration = 0;
async function readClassifications(urls) {
    const known = new Map(), generation = classificationGeneration;
    if (!catalogDisk || !urls.length) return known;
    try {
        const rows = await catalogDisk.read('classifications', urls);
        if (generation !== classificationGeneration) return known;
        for (const [url, {time, data}] of rows) {
            const age = Date.now() - time;
            if (age >= 0 && age < 180 * dayMs && typeof data === 'boolean') known.set(url, data);
        }
    } catch { /* Fall back to the detail lookup. */ }
    return known;
}

function saveClassification(detail, time) {
    if (detail.source !== 'AV123' || typeof detail.uncensored !== 'boolean') return;
    try { rememberFavoriteClassification(detail.url, detail.uncensored); }
    catch { notice('无法保存作品分类'); }
    return catalogDisk?.put('classifications', detail.url, detail.uncensored, time);
}

// Pending requests are shared even when the memory LRU is full.
function catalogCache(limit) {
    const ready = new Map(), pending = new Map();
    function get(name, key, lifetime, load) {
        if (pending.has(key)) return pending.get(key);
        const cached = ready.get(key);
        if (cached) {
            ready.delete(key);
            if ((cached.offline || cached.time <= Date.now()) && cached.expires > Date.now()) {
                ready.set(key, cached);
                return cached;
            }
        }
        const entry = {name, refreshing:true};
        const current = () => pending.get(key) === entry;
        const generation = classificationGeneration;
        pending.set(key, entry);
        async function resolve() {
            let old = cached;
            if (!old && catalogDisk && name !== 'rankings') {
                try { old = (await catalogDisk.read(name, [key])).get(key); }
                catch { /* Storage may be unavailable. Keep the network path usable. */ }
            }
            if (old && name !== 'rankings') {
                entry.data = old.data;
                entry.time = old.time;
                const age = Date.now() - old.time;
                if (age >= 0 && age < lifetime) return;
                if (current()) entry.onPreview?.();
            }
            let data;
            try { data = await load(); }
            catch (error) {
                if (!entry.data) throw error;
                entry.offline = true;
                return;
            }
            entry.data = data;
            entry.time = Date.now();
            if (!current() || name === 'rankings') return;
            try {
                const classification = name === 'details' && generation === classificationGeneration
                    ? saveClassification(data, entry.time) : null;
                await Promise.all([classification, catalogDisk?.put(name, key, data, entry.time)]);
            } catch { /* A failed cache write must not hide fresh results. */ }
        }
        entry.job = resolve().then(() => {
            if (current()) {
                entry.expires = entry.offline || entry.data.cachedDay ? Date.now() + minute : entry.time + lifetime;
                ready.set(key, entry);
                if (ready.size > limit) ready.delete(ready.keys().next().value);
            }
            return entry.data;
        }, error => {
            entry.error = error;
            throw error;
        }).finally(() => {
            entry.refreshing = false;
            delete entry.onPreview;
            if (current()) pending.delete(key);
        });
        return entry;
    }
    function clear(name) {
        for (const map of [ready, pending])
            for (const [key, entry] of map)
                if (!name || entry.name === name) map.delete(key);
    }
    return {get, count:() => ready.size, clear};
}

const listCache = catalogCache(48);
const detailCache = catalogCache(96);
function cachedList(args) {
    const {source, actress = '', q = '', period = '', page = 1} = args;
    const day = period ? new Date().toDateString() : '';
    // Keep previously cached chronological bad.news pages out of the hot feed.
    const cacheSource = source === 'BADNEWS' ? 'BADNEWS:hot' : source;
    const key = JSON.stringify([cacheSource, actress, q, period, page, day]);
    const name = period ? 'rankings' : actress ? 'actress' : q ? 'search' : 'home';
    const minutes = period ? 1440 : actress ? 360 : 30;
    return listCache.get(name, key, minutes * minute, () => request('list', args));
}

function cachedDetail(row) {
    const {source, url} = row;
    return detailCache.get('details', JSON.stringify([source, url]), dayMs,
        () => request('detail', {source, url}));
}

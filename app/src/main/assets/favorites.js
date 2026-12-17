'use strict';

function av123Uncensored(row) {
    if (row.source !== 'AV123' || row.kind === 'actress') return;
    if (typeof row.uncensored === 'boolean') return row.uncensored;
    if (/-uncensored(?:-leaked)?$/i.test(row.url)) return true;
}

function cleanRow(row) {
    const {source,url,code,title,cover,description} = row;
    if (row.kind === 'actress') return {kind:'actress',source,url,title,cover};
    const work = {source,url,code,title,cover,description:(description || '').slice(0,3000)};
    const uncensored = av123Uncensored(row);
    if (uncensored !== undefined) work.uncensored = uncensored;
    return work;
}

// The saved key also holds the old array of rows. Upgrade it in place on the first change.
function favoriteState(){
    const saved=read('saved',[]);
    if(!Array.isArray(saved))return saved;
    return {version:1,entries:saved.map((row,index)=>({url:row.url,changed:saved.length-index,revision:'',row:cleanRow(row)}))};
}
function favoriteRecords(){return favoriteState().entries;}
function rememberFavoriteClassification(url, uncensored) {
    const state = favoriteState();
    const row = state.entries.find(entry => entry.url === url)?.row;
    if (row?.source === 'AV123' && row.uncensored !== uncensored) {
        // Cache fetched metadata without moving the favorite or creating a user edit.
        row.uncensored = uncensored;
        write('saved', state);
    }
}
function favoriteRows(){
    return favoriteRecords().filter(entry=>entry.row)
        .sort((a,b)=>b.changed-a.changed).map(entry=>entry.row);
}
function toggleFavorite(row) {
    const added = !favoriteRecords().some(entry => entry.url === row.url && entry.row);
    saveFavorite(row, added);
    return added;
}
function fillFavoriteAvatar(person) {
    const saved = favoriteRecords().find(entry => entry.url === person.url)?.row;
    if (saved?.kind === 'actress' && !saved.cover && webUrl(person.cover))
        saveFavorite({...saved, cover:person.cover}, true);
}
function saveFavorite(row, added){
    const state=favoriteState(), entries=state.entries, old=entries.find(e=>e.url===row.url);
    const rest=entries.filter(e=>e.url!==row.url);
    if(added || row.source!=='LOCAL'){
        rest.unshift({url:row.url,changed:Math.max(Date.now(),(old?.changed||0)+1),
            revision:Array.from(crypto.getRandomValues(new Uint32Array(4)),n=>n.toString(16).padStart(8,'0')).join(''),
            row:added?row:null});
    }
    state.entries=rest;
    const online=row.source!=='LOCAL' && webUrl(row.url);
    if(online && state.sync && !state.sync.pending.includes(row.url))state.sync.pending.push(row.url);
    write('saved',state);
    if(online)scheduleFavoriteSync();
}
function webUrl(value){
    if(typeof value!=='string' || !value.startsWith('https://'))return false;
    try{const u=new URL(value);return !!u.hostname && !u.username && !u.password;}catch{return false;}
}
function remoteEntries(doc){
    if(doc?.version!==1 || !Array.isArray(doc.entries))throw Error('无法识别远端收藏文件版本');
    const seen=new Set();
    return doc.entries.map(e=>{
        if(!e || !webUrl(e.url) || !Number.isSafeInteger(e.changed) || e.changed<0 ||
                e.changed>=Number.MAX_SAFE_INTEGER || typeof e.revision!=='string' || seen.has(e.url))
            throw Error('远端收藏记录无效');
        seen.add(e.url);
        let row=null;
        if(e.row!==null){
            const r=e.row;
            if (r?.kind === 'actress' && (!['JABLE','AV123','MISSAV','NETFLAV'].includes(r.source) ||
                    typeof r.title !== 'string' || !r.title.trim())) throw Error('远端女优信息无效');
            if(!r || r.url!==e.url || !(Object.hasOwn(sources,r.source)||Object.hasOwn(boards,r.source)) ||
                    ['title','code','cover','description'].some(k=>r[k]!=null && typeof r[k]!=='string'))
                throw Error('远端作品信息无效');
            row=cleanRow(r);
            if(row.cover && !webUrl(row.cover))row.cover='';
        }
        return {url:e.url,changed:e.changed,revision:e.revision,row};
    });
}
function compareFavorite(a,b){
    if(a.changed!==b.changed)return a.changed-b.changed;
    if(a.revision!==b.revision)return a.revision>b.revision?1:-1;
    const first=JSON.stringify(a.row), second=JSON.stringify(b.row);
    return first===second?0:first>second?1:-1;
}
function mergeFavorites(local,remote){
    const merged=new Map(local.map(e=>[e.url,e]));
    for(const entry of remote){
        const old=merged.get(entry.url);
        if(!old || compareFavorite(entry,old)>0)merged.set(entry.url,entry);
    }
    return Array.from(merged.values()).sort((a,b)=>a.url<b.url?-1:a.url>b.url?1:0);
}
function onlineFavorites(entries){return entries.filter(e=>webUrl(e.url) && e.row?.source!=='LOCAL');}

// The cursor, merged records and pending URLs share one localStorage write.
// An interrupted upload is replayed from its numbered file before another append.
function acceptBatch(device,number,records){
    const state=favoriteState();
    const local=new Map(state.entries.map(entry=>[entry.url,entry]));
    const confirmed=new Set();
    for(const entry of records){
        const old=local.get(entry.url);
        const order=old?compareFavorite(entry,old):1;
        if(order>=0)confirmed.add(entry.url);
        if(order>0){
            local.set(entry.url,entry);
            favoriteViewChanged=true;
        }
    }
    state.entries=Array.from(local.values());
    state.sync.pending=state.sync.pending.filter(url=>!confirmed.has(url));
    state.sync.cursors[device]=number;
    write('saved',state);
}

async function pullDevice(profile,device){
    let number=(favoriteState().sync.cursors[device]||0)+1;
    for(;;number++){
        const batch=await request('davBatch',{profile,device,number});
        if(!batch.exists)return;
        acceptBatch(device,number,remoteEntries(batch.document));
    }
}

async function synchronizeFavorites(profile){
    const devices=new Set(await request('davDevices',{profile}));
    const checkpoint=favoriteState().sync;
    const firstSync=checkpoint?.profile!==profile;
    // A restored or removed journal needs a new sequence starting at 1.
    if(firstSync || Object.keys(checkpoint.cursors).some(device=>!devices.has(device))){
        let baseline=[];
        if(firstSync){
            const legacy=await request('davRead');
            if(legacy.profile!==profile)throw Error('连接设置已变更，请重新同步');
            if(legacy.exists)baseline=remoteEntries(legacy.document);
        }
        const state=favoriteState();
        state.entries=mergeFavorites(state.entries,baseline);
        if(baseline.length)favoriteViewChanged=true;
        state.sync={profile,cursors:{},pending:onlineFavorites(state.entries).map(e=>e.url)};
        write('saved',state);
    }
    // Probe our own next slot even if the directory listing has not caught up with a lost PUT reply.
    if(favoriteState().sync.pending.length)devices.add(profile);
    for(const device of devices)await pullDevice(profile,device);
    for(;;){
        const state=favoriteState();
        if(!state.sync.pending.length)return onlineFavorites(state.entries).filter(e=>e.row).length;
        const pending=new Set(state.sync.pending.slice(0,64));
        const entries=state.entries.filter(e=>pending.has(e.url));
        // Bound both the initial import and offline backlogs to the bridge's byte limit.
        while(entries.length>1 && new Blob([JSON.stringify(entries)]).size>3*1024*1024-1024)
            entries.length=Math.ceil(entries.length/2);
        const number=(state.sync.cursors[profile]||0)+1;
        const result=await request('davAppend',{profile,number,document:{version:1,entries}});
        if(result.conflict){
            const existing=await request('davBatch',{profile,device:profile,number});
            if(!existing.exists)throw Error('收藏批次暂不可读，请稍后同步');
            acceptBatch(profile,number,remoteEntries(existing.document));
        }else acceptBatch(profile,number,entries);
    }
}

let favoriteSyncJob, favoriteSyncTimer, favoriteRetryDelay=15000, favoriteViewChanged=false;
let subscriptionFeedback='';
function syncSummary(count){
    return '同步完成，共 '+count+' 项在线收藏。'+(subscriptionFeedback?subscriptionFeedback+'。':'');
}
async function synchronizeWebDav(){
    const {directory,profile,syncSubscription,hasPassword}=await request('davSettings');
    if(!directory)return null;
    const count=await synchronizeFavorites(profile);
    subscriptionFeedback='';
    if(syncSubscription && hasPassword){
        try{
            const result=await request('davSubscription',{profile});
            subscriptionFeedback=result.message;
        }catch(e){
            throw Error('收藏已同步，订阅链接同步失败：'+e.message);
        }
    }
    return count;
}
function syncFavorites(){
    if(!favoriteSyncJob){
        favoriteSyncJob=synchronizeWebDav().finally(()=>{favoriteSyncJob=null;});
    }
    return favoriteSyncJob;
}
function scheduleSubscriptionSync(){
    // A link edit may land after the active sync has already read its local snapshot.
    if(favoriteSyncJob)favoriteSyncJob.then(()=>scheduleFavoriteSync(),()=>scheduleFavoriteSync());
    else scheduleFavoriteSync();
}
function scheduleFavoriteSync(delay=1500){
    clearTimeout(favoriteSyncTimer);
    favoriteSyncTimer=setTimeout(async()=>{
        try{
            const count=await syncFavorites();
            favoriteRetryDelay=15000;
            if(count!==null)favoriteSyncFeedback(syncSummary(count));
        }catch(e){
            favoriteSyncFeedback('自动同步失败：'+e.message+'。稍后将重试。');
            scheduleFavoriteSync(favoriteRetryDelay);
            favoriteRetryDelay=Math.min(300000,favoriteRetryDelay*2);
        }
    },delay);
}

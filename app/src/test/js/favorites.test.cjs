const {test}=require('node:test');
const assert=require('node:assert/strict');
const vm=require('node:vm');
const fs=require('node:fs');
const path=require('node:path');
const script=fs.readFileSync(path.join(__dirname,'../../main/assets/favorites.js'),'utf8');
const a={source:'JAVDB',url:'https://javdb.com/v/a',title:'A'};
const b={...a,url:'https://javdb.com/v/b',title:'B'};
const local={source:'LOCAL',url:'content://video/123',title:'Local'};
const doc=entries=>({version:1,entries});

function device(server,profile,storage={saved:[]}) {
    const calls=[], feedback=[];
    let timer;
    const context=vm.createContext({
        crypto:require('node:crypto').webcrypto,URL,Blob,sources:{JAVDB:'JavDB',JABLE:'JableTV',AV123:'123AV',MISSAV:'MissAV',NETFLAV:'Netflav'},boards:{},
        read:(k,v)=>structuredClone(storage[k]??v),write:(k,v)=>storage[k]=structuredClone(v),
        favoriteSyncFeedback:m=>feedback.push(m),
        setTimeout:fn=>{timer=fn;return 1;},clearTimeout:()=>{timer=null;},
        request:async(name,args={})=>{
            calls.push({name,args});
            if(name==='davSettings')return {profile,directory:profile?'https://dav.example/':'',...server.config};
            if(server.offline)throw Error('offline');
            if(name==='davRead')return {profile,exists:!!server.old,document:structuredClone(server.old)};
            assert.equal(args.profile,profile);
            if(name==='davDevices')return Object.keys(server.logs);
            if(name==='davSubscription')return server.subscription();
            if(name==='davBatch'){
                const batch=server.logs[args.device]?.[args.number-1];
                return {exists:!!batch,document:structuredClone(batch)};
            }
            assert.equal(name,'davAppend');
            if(server.beforeAppend){const fn=server.beforeAppend;delete server.beforeAppend;await fn();}
            const batches=server.logs[profile]??=[];
            if(batches.length>=args.number)return {conflict:true};
            assert.equal(args.number,batches.length+1);
            batches.push(structuredClone(args.document));
            if(server.dropReply){server.dropReply=false;throw Error('连接中断');}
            return {conflict:false};
        }
    });
    vm.runInContext(script,context);
    return {app:context,calls,feedback,storage,runTimer:async()=>{
        assert.ok(timer);const fn=timer;timer=null;await fn();
    },hasTimer:()=>!!timer};
}

test('imports legacy favorites once, syncs independent changes, skips confirmed batches',async()=>{
    const server={logs:{},old:doc([{url:a.url,changed:1,revision:'',row:a}])};
    const first=device(server,'first',{saved:[local]}), second=device(server,'second',{saved:[b]});
    server.beforeAppend=()=>second.app.syncFavorites();
    await first.app.syncFavorites();
    assert.equal(await first.app.syncFavorites(),2);
    assert.equal(first.app.favoriteRows().length,3);
    assert.ok(!JSON.stringify(server.logs).includes('content:'));
    await second.app.syncFavorites();
    second.app.toggleFavorite(a);
    await second.runTimer();
    assert.equal(server.logs.second.at(-1).entries.length,1);
    assert.equal(server.logs.second.at(-1).entries[0].row,null);
    assert.equal(await first.app.syncFavorites(),1);
    first.app.toggleFavorite(a);
    await first.runTimer();
    assert.equal(await second.app.syncFavorites(),2);
    assert.equal(first.calls.filter(c=>c.name==='davRead').length,1);
    first.calls.length=0;
    await first.app.syncFavorites();
    assert.ok(first.calls.every(({name,args})=>name!=='davAppend' &&
        (name!=='davBatch'||args.number>server.logs[args.device].length)));
});

test('syncs actress profiles alongside legacy works and removes only the selected profile',async()=>{
    const server={logs:{}}, first=device(server,'first',{saved:[a]}), second=device(server,'second');
    const person={kind:'actress',source:'JABLE',url:'https://fs1.app/models/example/',
        title:'Example',cover:'https://fs1.app/photo.jpg'};
    const other={...person,source:'AV123',url:'https://123av.com/cn/actresses/example'};
    first.app.toggleFavorite({...person,cover:''});
    second.app.toggleFavorite(other);
    await first.runTimer();
    first.app.fillFavoriteAvatar(person);
    await first.runTimer();
    await second.runTimer();
    assert.equal(await first.app.syncFavorites(),3);
    const rows=second.app.favoriteRows();
    assert.equal(rows.filter(r=>r.kind==='actress').length,2);
    assert.deepEqual(structuredClone(rows.find(r=>r.url===person.url)),person);
    server.offline=true;
    second.app.toggleFavorite(person);
    second.app.fillFavoriteAvatar(person);
    await second.runTimer();
    server.offline=false;
    await second.app.syncFavorites();
    assert.equal(await first.app.syncFavorites(),2);
    assert.deepEqual(Array.from(first.app.favoriteRows(),r=>r.url).sort(),[a.url,other.url].sort());
});

test('preserves Netflav video and profile query parameters when syncing',async()=>{
    const server={logs:{}}, first=device(server,'first'), second=device(server,'second');
    const work={source:'NETFLAV',title:'Example',url:'https://netflav.com/video?id=AbCd12ef34'};
    const person={kind:'actress',source:'NETFLAV',title:'Test Name',
        url:'https://netflav.com/all?actress=Test%20Name'};
    first.app.toggleFavorite(work);
    first.app.toggleFavorite(person);
    await first.runTimer();
    await second.app.syncFavorites();
    const rows=second.app.favoriteRows();
    assert.equal(rows.find(row=>row.kind==='actress').url,person.url);
    assert.ok(rows.some(row=>row.url===work.url && row.source==='NETFLAV'));
});

test('keeps 123AV classifications for old and synced favorites without reordering them',async()=>{
    const server={logs:{}};
    const work={source:'AV123',url:'https://123av.com/cn/v/test-120',title:'Test'};
    const leaked={...work,url:work.url+'-uncensored-leaked'};
    const first=device(server,'first',{saved:[leaked,work]});
    assert.equal(first.app.av123Uncensored(leaked),true);
    assert.equal(first.app.av123Uncensored({...leaked,source:'JABLE'}),undefined);
    assert.equal(first.app.av123Uncensored(work),undefined);
    first.app.rememberFavoriteClassification(work.url,true);
    await first.app.syncFavorites();
    const second=device(server,'second');
    await second.app.syncFavorites();
    assert.deepEqual(Array.from(second.app.favoriteRows(),r=>[r.url,r.uncensored]),
        [[leaked.url,true],[work.url,true]]);
    assert.equal(first.app.cleanRow({...leaked,uncensored:false}).uncensored,false);
});

test('debounces rapid toggles and preserves edits during upload',async()=>{
    const server={logs:{}}, d=device(server,'first');
    d.app.toggleFavorite(a);
    d.app.toggleFavorite(a);
    d.app.toggleFavorite(a);
    assert.equal(d.calls.length,0);
    server.beforeAppend=()=>d.app.toggleFavorite(b);
    await d.runTimer();
    assert.deepEqual(server.logs.first.map(batch=>batch.entries.map(e=>e.url)),[[a.url],[b.url]]);
    assert.equal(d.storage.saved.sync.pending.length,0);
});

test('retries offline edits after restart and recovers an acknowledged-on-server upload',async()=>{
    const server={logs:{}}, d=device(server,'first');
    await d.app.syncFavorites();
    server.offline=true;
    d.app.toggleFavorite(a);
    await d.runTimer();
    assert.match(d.feedback.at(-1),/稍后将重试/);
    assert.ok(d.hasTimer());
    assert.equal(d.storage.saved.sync.pending.length,1);
    const restart=device(server,'first',d.storage);
    server.offline=false;server.dropReply=true;
    await assert.rejects(restart.app.syncFavorites(),/连接中断/);
    assert.equal(server.logs.first.length,1);
    restart.app.toggleFavorite(a);
    await restart.runTimer();
    assert.equal(server.logs.first.length,2);
    assert.equal(server.logs.first[1].entries[0].row,null);
    assert.equal(d.storage.saved.sync.pending.length,0);
});

test('rejects corrupt remote data without advancing the cursor or acknowledging local edits',async()=>{
    const server={logs:{}}, d=device(server,'first');
    await d.app.syncFavorites();
    d.app.toggleFavorite(a);
    server.logs.other=[doc([{url:b.url,changed:2,revision:'b',row:local}])];
    await assert.rejects(d.app.syncFavorites(),/无效/);
    assert.equal(d.storage.saved.sync.cursors.other,undefined);
    assert.deepEqual(d.storage.saved.sync.pending,[a.url]);
    assert.equal(d.app.favoriteRows().length,1);
});

test('unconfigured devices and local-only edits do not issue WebDAV requests',async()=>{
    const server={logs:{}}, d=device(server,'');
    d.app.toggleFavorite(local);
    assert.equal(d.hasTimer(),false);
    d.app.toggleFavorite(a);
    await d.runTimer();
    assert.deepEqual(d.calls.map(c=>c.name),['davSettings']);
});

test('rebuilds a removed device directory from sequence one for fresh installs',async()=>{
    const server={logs:{}}, first=device(server,'first');
    first.app.toggleFavorite(a);
    await first.runTimer();
    delete server.logs.first;
    first.app.toggleFavorite(b);
    await first.runTimer();
    assert.equal(server.logs.first.length,1);
    const newcomer=device(server,'new');
    assert.equal(await newcomer.app.syncFavorites(),2);
    assert.equal(server.logs.new,undefined);
});

test('joining a running sync shares its upload and never clears a newer removal',async()=>{
    const server={logs:{}}, first=device(server,'first');
    first.app.toggleFavorite(a);
    let joined;
    server.beforeAppend=()=>{
        first.app.toggleFavorite(a);
        joined=first.app.syncFavorites();
    };
    const initial=first.app.syncFavorites();
    assert.equal(await initial,0);
    assert.equal(initial,joined);
    assert.equal(server.logs.first[0].entries[0].row.url,a.url);
    assert.equal(server.logs.first[1].entries[0].row,null);
    assert.equal(first.storage.saved.sync.pending.length,0);
});

test('subscription sync is separate from favorite records and disabled without a password',async()=>{
    const server={logs:{},config:{syncSubscription:true,hasPassword:false}};
    const d=device(server,'first');
    d.app.toggleFavorite(a);
    await d.runTimer();
    server.config={syncSubscription:false,hasPassword:true};
    await d.app.syncFavorites();
    assert.equal(d.calls.some(c=>c.name==='davSubscription'),false);
    server.config.syncSubscription=true;
    server.subscription=()=>{throw Error('密码不一致');};
    d.app.toggleFavorite(b);
    await d.runTimer();
    assert.match(d.feedback.at(-1),/收藏已同步.*密码不一致/);
    assert.equal(d.storage.saved.sync.pending.length,0);
    server.subscription=()=>({message:'订阅链接已同步'});
    await d.runTimer();
    assert.match(d.feedback.at(-1),/2 项在线收藏.*订阅链接已同步/);
    assert.equal(server.logs.first.length,2);
    assert.deepEqual(structuredClone(d.calls.at(-1).args),{profile:'first'});
});

test('a link change during an upload schedules another pass without a favorite edit',async()=>{
    const server={logs:{},config:{syncSubscription:true,hasPassword:true}};
    const d=device(server,'first');
    let calls=0;
    server.subscription=()=>{
        if(++calls===1)d.app.scheduleSubscriptionSync();
        return {message:''};
    };
    await d.app.syncFavorites();
    await d.runTimer();
    assert.equal(calls,2);
    assert.deepEqual(server.logs,{});
});

'use strict';
const main = document.getElementById('main');
const pageScroll = document.getElementById('page-scroll');
const searchSources = {AV123:'123AV', JABLE:'JableTV', MISSAV:'MissAV', NETFLAV:'Netflav', JAVDB:'JavDB', JAVBUS:'JavBus', AVBASE:'AVBase'};
const sources = {...searchSources, BADNEWS:'bad.news'};
const defaultLatestSources = ['JABLE','MISSAV','AV123','NETFLAV'];
const playable = ['AV123','JABLE','MISSAV','BADNEWS'];
const boards = {JAVDB:'JavDB', JAVMENU:'JavMenu', NETFLAV:'Netflav', IPPONDO:'一本道', MUSUME:'天然むすめ', PACO:'パコパコママ'};
const studioBoards = ['IPPONDO','MUSUME','PACO'];
localStorage.removeItem('terms');
const periods = {daily:'日榜',weekly:'周榜',monthly:'月榜'};
const netflavPeriods = {all:'全部',month1:'本月',month2:'上月',month3:'2 个月前',
    month4:'3 个月前',month5:'4 个月前',month6:'5 个月前'};
const pending = new Map();
let sequence = 0, timer;
const stack = [{type:'home'}];
const page = () => stack[stack.length-1];
const read = (key,fallback) => { try { return JSON.parse(localStorage.getItem(key)) ?? fallback; } catch { return fallback; } };
function write(key,value){localStorage.setItem(key,JSON.stringify(value));}
function request(method,args={}) {
    return new Promise((resolve,reject)=>{
        const id=++sequence;
        pending.set(id,{resolve,reject});
        Pilot.request(id,method,JSON.stringify(args));
    });
}
window.receive=(id,value,error)=>{
    const job=pending.get(id); if(!job) return;
    pending.delete(id);
    if(error) job.reject(new Error(error));
    else {try { job.resolve(JSON.parse(value)); } catch(e){ job.reject(e); }}
};
function notice(message) {
    const n=document.getElementById('notice'); n.textContent=message; n.hidden=false;
    clearTimeout(timer); timer=setTimeout(()=>n.hidden=true,4500);
}
function node(tag,text='',cls=''){
    const e=document.createElement(tag); if(text)e.textContent=text; if(cls)e.className=cls; return e;
}
function add(to,...items){to.append(...items);return to;}
function btn(label,action,cls=''){
    const b=node('button',label,cls);
    b.type='button';
    b.onclick=async()=>{b.disabled=true;try{await action();}catch(e){notice(e.message);}finally{b.disabled=false;}};
    return b;
}
function select(values,current,handler){
    const el=node('select');
    for(const [id,label] of Object.entries(values)){const o=node('option',label);o.value=id;el.append(o);}
    el.value=current; el.onchange=()=>handler(el.value);return el;
}
const systemTheme = matchMedia('(prefers-color-scheme: dark)');
const themeNames = {system:'跟随系统', light:'浅色', dark:'深色'};
function themeMode() {
    const value = read('theme', 'system');
    return Object.hasOwn(themeNames, value) ? value : 'system';
}
function applyTheme() {
    const mode = themeMode();
    const dark = mode === 'system' ? (window.Pilot?.isSystemDark?.() ?? systemTheme.matches) : mode === 'dark';
    document.documentElement.dataset.theme = dark ? 'dark' : 'light';
    window.Pilot?.setAppearance?.(mode);
}
applyTheme();
systemTheme.addEventListener('change', applyTheme);

const backButton = document.getElementById('back');
backButton.append(icon('back'));
backButton.onclick = () => window.backPage();
function openSearch() {
    navigate({type:'search', query:''});
}
const searchButton = document.getElementById('open-search');
searchButton.append(icon('search'));
searchButton.onclick = openSearch;
const settingsButton = document.getElementById('settings');
settingsButton.append(icon('settings'));
settingsButton.onclick = () => navigate({type:'settings'});
const tabs = {home:stack[0], rank:{type:'rank'}, saved:{type:'saved'}};
function clearPageCaches(name) {
    if (!name || name === 'classifications') classificationGeneration++;
    listCache.clear(name);
    detailCache.clear(name);
    for (const p of new Set([...stack, ...Object.values(tabs)])) {
        for (const [id, entry] of Object.entries(p.groups || {}))
            if (!name || entry.name === name) delete p.groups[id];
        if (!name || name === 'details') delete p.detailEntry;
        if (!name || name === 'search') delete p.seriesEntry;
    }
    const names = name ? [name] : Object.keys(diskLimits);
    if (catalogDisk && (!name || Object.hasOwn(diskLimits, name))) return catalogDisk.clear(names);
}
const tabOrder = Object.keys(tabs);
const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');
let snapshotTransition, pendingPaint, entryAnimation;

function finishPageMotion() {
    snapshotTransition?.skipTransition();
    snapshotTransition = null;
    // A second navigation can arrive before WebView has captured the first page.
    pendingPaint?.();
    entryAnimation?.cancel();
    entryAnimation = null;
}
reducedMotion.addEventListener('change', finishPageMotion);

function showDestination(motion) {
    const destination = page();
    const focusSearch = motion === 'push' && destination.type === 'search';
    function paint() {
        render();
        pageScroll.scrollTop = destination.scroll || 0;
        if (focusSearch) document.getElementById('query').focus();
    }
    if (reducedMotion.matches) { paint(); return; }

    const peer = motion === 'next-tab' || motion === 'previous-tab';
    document.documentElement.dataset.pageMotion = motion;
    // Keep tab selection and the search field's keyboard activation synchronous.
    if (!peer && !focusSearch && document.startViewTransition) {
        const commit = () => {
            if (pendingPaint !== commit) return;
            pendingPaint = null;
            paint();
        };
        pendingPaint = commit;
        const transition = document.startViewTransition(commit);
        snapshotTransition = transition;
        transition.finished.then(() => {
            if (snapshotTransition === transition) snapshotTransition = null;
        });
        return;
    }
    paint();
    entryAnimation = main.animate([
        {opacity: .35, transform: 'translateX(var(--page-enter-x))'},
        {opacity: 1, transform: 'translateX(0)'}
    ], {duration: peer ? 190 : 250, easing: 'cubic-bezier(.2,.75,.2,1)'});
}
function tabMotion(from, to) {
    return tabOrder.indexOf(to) > tabOrder.indexOf(from) ? 'next-tab' : 'previous-tab';
}
function leavePage() {
    page().scroll = pageScroll.scrollTop;
    if (page().type === 'detail') request('cancelPlay').catch(()=>{});
}
function navigate(p) {
    finishPageMotion();
    leavePage();
    stack.push(p);
    showDestination('push');
}
window.backPage = () => {
    finishPageMotion();
    if (stack.length === 1) return false;
    leavePage();
    const previous = stack.pop();
    showDestination(Object.hasOwn(tabs, previous.type) ? tabMotion(previous.type, page().type) : 'pop');
    return true;
};
document.querySelectorAll('nav button').forEach(button => {
    const tab = button.dataset.tab;
    button.prepend(icon(tab));
    button.onclick = () => {
        finishPageMotion();
        if (page() === tabs[tab]) { pageScroll.scrollTop = 0; return; }
        const motion = tabMotion(page().type, tab);
        leavePage();
        stack.splice(1);
        if (tab !== 'home') stack.push(tabs[tab]);
        showDestination(motion);
    };
});
const headingObserver = new IntersectionObserver(entries => {
    for (const entry of entries) {
        if (entry.target.isConnected) document.body.classList.toggle('collapsed', !entry.isIntersecting && entry.boundingClientRect.top < 64);
    }
}, {root:pageScroll, rootMargin:'-58px 0px 0px 0px'});

const sourceName = id=>sources[id] || boards[id] || '本地';
function favorite(row){return favoriteRows().some(x=>x.url===row.url);}
function toggle(row){
    const added=toggleFavorite(cleanRow(row));
    notice(added?'已收藏':'已移出收藏');
    render();
}
function imageCandidates(urls) {
    const host = page().type === 'saved' ? 'https://favorite-images.invalid' : 'https://catalog-images.invalid';
    return urls.map(url => url.startsWith('/covers/') ? host + url : host + '/remote?url=' + encodeURIComponent(url));
}
function workCover(row,onFailure,lazy=false){
    const original=webUrl(row.cover)?row.cover:'';
    const match=row.source==='AV123' && /^https:\/\/123av\.com\/cn\/v\/([A-Za-z0-9_-]{1,160})$/.exec(row.url);
    let artwork=match?'/covers/123av/'+match[1]:'';
    if(artwork && original.startsWith('https://icdn.123av.me/'))
        artwork+='?asset='+encodeURIComponent(original);
    const preferArtwork=page().type==='saved' || original.includes('/preview/');
    const urls=imageCandidates([...new Set((preferArtwork?[artwork,original]:[original,artwork]).filter(Boolean))]);
    if(!urls.length)return null;
    const img=node('img');img.alt='';img.referrerPolicy='no-referrer';
    if(lazy)img.loading='lazy';
    img.onerror=()=>{if(urls.length)img.src=urls.shift();else onFailure(img);};
    img.src=urls.shift();return img;
}
const coverRows = new WeakMap();
const visibleCovers = new Set();
let checkingCovers = false;
const coverObserver = new IntersectionObserver(entries => {
    for (const {target, isIntersecting} of entries) {
        if (isIntersecting && target.isConnected) visibleCovers.add(target);
        else visibleCovers.delete(target);
    }
    checkVisibleCovers();
}, {root:pageScroll});

function uncensoredBadge() { return node('span', '无码', 'uncensored-badge'); }

async function checkVisibleCovers() {
    if (checkingCovers) return;
    checkingCovers = true;
    try {
        // Leave room in the native request pool for navigation and playback.
        for (const art of visibleCovers) {
            visibleCovers.delete(art);
            coverObserver.unobserve(art);
            if (!art.isConnected) continue;
            const row = coverRows.get(art);
            try {
                const detail = await cachedDetail(row).job;
                if (typeof detail.uncensored === 'boolean') row.uncensored = detail.uncensored;
                if (detail.uncensored === true && art.isConnected) art.append(uncensoredBadge());
            } catch { /* Leave the category unknown until the next visit. */ }
        }
    } finally { checkingCovers = false; }
}

function grid(rows, rankOffset = null) {
    const ranked = rankOffset !== null;
    const showUncensoredBadges = ['home', 'saved', 'results', 'detail', 'actress'].includes(page().type);
    const unknown = [];
    const out = node('div', '', ranked ? 'rank-list panel' : 'grid');
    rows.forEach((row, index) => {
        // Keep badge lookups local to the card so clearing classifications leaves no flags in cached lists.
        const work = row.source === 'AV123' ? {...row} : row;
        const card = btn('', () => navigate({type:'detail', row:work}), ranked ? 'rank-card' : 'card');
        if (ranked) {
            const rank = rankOffset + index + 1;
            card.append(node('span', String(rank).padStart(2, '0'), rank <= 3 ? 'rank-number top' : 'rank-number'));
        }
        const art = node('div', '', 'art');
        const fallback = failed => { failed?.remove(); art.prepend(icon('film')); };
        const image = workCover(row, fallback, true);
        if (image) art.append(image); else fallback();
        if (showUncensoredBadges && row.source === 'AV123') {
            const uncensored = av123Uncensored(row);
            if (uncensored) art.append(uncensoredBadge());
            else if (uncensored === undefined) {
                unknown.push({art, row:work});
            }
        }
        const info = node('div', '', 'card-info');
        const name = row.title || row.code || sourceName(row.source);
        info.append(node('strong', name));
        info.append(node('small', row.code && row.code !== name ? row.code : sourceName(row.source)));
        card.append(art, info);
        out.append(card);
    });
    // Read all classifications at once so a slow network lookup cannot delay known badges.
    if (unknown.length) readClassifications(unknown.map(({row}) => row.url)).then(known => {
        for (const {art, row} of unknown) {
            if (!art.isConnected) continue;
            if (known.has(row.url)) {
                row.uncensored = known.get(row.url);
                if (row.uncensored) art.append(uncensoredBadge());
            } else {
                coverRows.set(art, row);
                coverObserver.observe(art);
            }
        }
    });
    return out;
}
function title(text, cls = '') {
    const heading = node('h1', text, cls);
    main.append(heading);
    document.getElementById('compact-title').textContent = text;
    headingObserver.observe(heading);
    document.title = text + ' · Pilot';
    return heading;
}

function latestSources(){
    const saved=read('latestSources',[]);
    const ordered=new Map();
    if(Array.isArray(saved)){
        for(const entry of saved){
            if(entry && Object.prototype.hasOwnProperty.call(sources,entry.id) && typeof entry.visible==='boolean')
                ordered.set(entry.id,{id:entry.id,visible:entry.visible});
        }
    }
    for(const id of [...defaultLatestSources,...Object.keys(sources)]){
        if(!ordered.has(id))ordered.set(id,{id,visible:defaultLatestSources.includes(id)});
    }
    return Array.from(ordered.values());
}
function search(source,q,excludedSource){
    q=q.trim().slice(0,120);
    if(q)navigate({type:'results',source,q,excludedSource,number:1});
}
function searchPage(p) {
    title('搜索作品');
    const form = node('form', '', 'search');
    const input = node('input');
    input.id = 'query';
    input.type = 'search';
    input.enterKeyHint = 'search';
    input.maxLength = 120;
    input.placeholder = '搜索番号、标题或演员';
    input.setAttribute('aria-label', '搜索关键词');
    input.value = p.query;
    input.oninput = () => p.query = input.value;
    const submit = node('button', '搜索', 'primary');
    submit.type = 'submit';
    form.append(searchField(input), submit);
    const choice = select({ALL:'全部来源', ...searchSources}, read('source','AV123'), value => write('source',value));
    choice.id = 'source';
    const label = node('label', '搜索来源');
    label.htmlFor = choice.id;
    main.append(form, add(node('div','','preference panel'), label, choice));
    form.onsubmit = event => {
        event.preventDefault();
        if (!input.value.trim()) { input.focus(); notice('请输入搜索关键词'); return; }
        input.blur();
        search(choice.value, input.value);
    };
}

function listArgs(p, source) {
    return {source, q:p.q || '', period:p.period || '', page:p.number || 1, actress:p.actress?.url};
}
function loadLists(p,ids){
    if(p.type==='rank' && p.loadedDay!==new Date().toDateString()){
        p.groups=null;p.loadedDay=new Date().toDateString();
    }
    const groups=p.groups ||= {};
    for(const id of ids) {
        if(groups[id]?.error)continue;
        const entry = cachedList(listArgs(p,id));
        if (groups[id] === entry) continue;
        groups[id] = entry;
        function updateAvatar() {
            if (p.actress && entry.data?.avatar && p.groups === groups) {
                p.actress.cover = entry.data.avatar;
                if (page() === p) main.querySelector('.profile-title .avatar')?.replaceWith(avatar(p.actress));
                try { fillFavoriteAvatar(p.actress); }
                catch { notice('无法保存女优头像'); }
            }
        }
        if (entry.data) updateAvatar();
        if (!entry.refreshing) continue;
        function redraw() {
            updateAvatar();
            if (page() !== p || p.groups !== groups || groups[id] !== entry) return;
            const section = main.querySelector('.shelf[data-source="' + id + '"]');
            if (section) {
                drawShelf(p, id, section);
                drawPager(p);
            }
        }
        entry.onPreview = redraw;
        entry.job.then(redraw, redraw);
    }
}
function lists(p,ids){
    loadLists(p,ids);
    for (const id of ids) {
        const section = node('section', '', 'shelf');
        section.dataset.source = id;
        main.append(section);
        drawShelf(p, id, section);
    }
    const pager = node('div', '', 'pager');
    main.append(pager);
    drawPager(p);
}
function cacheNote(entry) {
    const when = new Date(entry.time).toLocaleString();
    const note = node('p', (entry.refreshing ? '正在更新，显示 ' : '更新失败，显示 ') + when + ' 的缓存', 'note');
    if (entry.offline) note.append(btn('重试', () => {
        entry.expires = 0;
        render();
    }, 'tonal'));
    return note;
}
function drawShelf(p, id, section) {
    const entry = p.groups[id];
    const {data:result, error} = entry;
    section.replaceChildren();
    const heading = node('div', '', 'section-heading');
    heading.append(node('h2', sourceName(id)));
    if (result?.items.length) heading.append(node('small', result.items.length + ' 部'));
    section.append(heading);
    if (!result && !error) {
        const skeleton = node('div', '', 'loading-grid');
        skeleton.setAttribute('role', 'status');
        skeleton.append(node('span', '正在读取 ' + sourceName(id), 'sr-only'));
        for (let i = 0; i < 2; i++) skeleton.append(node('div', '', 'skeleton'));
        section.append(skeleton);
    } else if (error) {
        const box = node('div', '', 'panel issue');
        box.append(add(node('strong'), icon('alert'), node('span','暂时无法读取列表')));
        const details = node('details');
        details.open = !!p.expandedErrors?.[id];
        details.ontoggle = () => { (p.expandedErrors ||= {})[id] = details.open; };
        details.append(node('summary','错误详情'), node('p', error.message));
        const retry = btn('重试', () => {
            delete p.groups[id];
            loadLists(p, [id]);
            drawShelf(p, id, section);
            drawPager(p);
        }, 'tonal');
        const open = btn('打开原站', () => request('openList',listArgs(p,id)));
        box.append(details, add(node('div','','row'), retry, open));
        section.append(box);
    } else {
        if (result.cachedDay) section.append(node('p','更新失败，显示 '+result.cachedDay+' 的缓存','note'));
        else if (entry.offline || entry.refreshing) section.append(cacheNote(entry));
        section.append(result.items.length ? grid(result.items, p.type === 'rank' ? (p.rankOffsets?.[p.number || 1] || 0) : null)
            : emptyState('search', '未找到作品'));
    }
}
function drawPager(p) {
    const pager = main.querySelector('.pager');
    const n = p.number || 1;
    const more = [...main.querySelectorAll('.shelf')].some(section => p.groups[section.dataset.source]?.data?.more);
    pager.hidden = n === 1 && !more;
    pager.replaceChildren();
    if (pager.hidden) return;
    function turn(next) {
        if (p.type === 'rank' && next > n) {
            (p.rankOffsets ||= {})[next] = (p.rankOffsets[n] || 0) + p.groups[p.source].data.items.length;
        }
        p.groups = null;
        p.number = next;
        render();
        pageScroll.scrollTop = 0;
    }
    if (n > 1) pager.append(btn('上一页', () => turn(n - 1)));
    pager.append(node('span', '第 ' + n + ' 页'));
    if (more) pager.append(btn('下一页', () => turn(n + 1)));
}
function watchDetailEntry(p, field, entry) {
    if (p[field] === entry) return;
    p[field] = entry;
    if (entry.refreshing) {
        const update = () => { if (page() === p && p[field] === entry) render(); };
        entry.onPreview = update;
        entry.job.then(update, update);
    }
}
function missAvRelated(p, display) {
    const slug = row => row.url.split('/').pop().toLowerCase();
    const seen = new Set([slug(display)]);
    const related = [];
    function collect(rows, prefix) {
        for (const row of rows) {
            if (row.source !== 'MISSAV' || seen.has(slug(row))) continue;
            if (display.code && row.code === display.code) continue;
            if (prefix && !row.code?.startsWith(prefix)) continue;
            seen.add(slug(row));
            related.push(row);
        }
    }
    collect(display.related || []);
    const prefix = display.code?.match(/^[A-Z]{2,12}-/i)?.[0];
    if (related.length || !prefix || !p.detailEntry?.data) return related;

    // Reuse the open lists while the series search is in flight.
    for (const entry of stack) collect(entry.groups?.MISSAV?.data?.items || [], prefix);
    if (!p.seriesEntry?.error) {
        watchDetailEntry(p, 'seriesEntry', cachedList({source:'MISSAV', q:prefix, page:1}));
    }
    collect(p.seriesEntry?.data?.items || [], prefix);
    return related.slice(0, 12);
}
function avatar(person) {
    const portrait = node('span', '', 'avatar');
    portrait.setAttribute('aria-hidden', 'true');
    const fallback = () => portrait.textContent = Array.from(person.title)[0] || '·';
    if (webUrl(person.cover)) {
        const img = node('img');
        img.alt = '';
        img.loading = 'lazy';
        img.referrerPolicy = 'no-referrer';
        const urls = imageCandidates([person.cover]);
        img.onerror = () => { if (urls.length) img.src = urls.shift(); else fallback(); };
        img.src = urls.shift();
        portrait.append(img);
    } else fallback();
    return portrait;
}
function openActress(person) {
    navigate({type:'actress', actress:person, number:1});
}
function actressPage(p) {
    const person = p.actress;
    const heading = title(person.title, 'profile-title');
    heading.prepend(avatar(person));
    const saved = favorite(person);
    main.append(iconAction(saved ? '取消收藏' : '收藏女优', saved ? 'check' : 'saved',
        () => toggle(person), saved ? 'tonal' : 'primary'));
    lists(p, [person.source]);
}
function actressGrid(people) {
    const out = node('div', '', 'grid');
    for (const person of people) {
        const card = btn('', () => openActress(person), 'profile-card');
        card.append(avatar(person), node('strong', person.title), node('small', sourceName(person.source)));
        out.append(card);
    }
    return out;
}
function detail(p) {
    const r=p.row,isLocal=r.source==='LOCAL';
    if (!isLocal && !studioBoards.includes(r.source) && !p.detailEntry?.error)
        watchDetailEntry(p, 'detailEntry', cachedDetail(r));
    const entry = p.detailEntry, data = entry?.data;
    const display = data ? {...r, ...data, cover:data.cover || r.cover} : r;
    const code = display.code?.trim() || r.code?.trim();
    title(display.title || r.title || display.code || '作品详情', 'work-title');
    const metadata = node('p', [sourceName(r.source), code].filter(Boolean).join(' · '), 'metadata');
    if (av123Uncensored(display)) metadata.append(uncensoredBadge());
    main.append(metadata);
    const img = workCover(display, failed => failed.hidden = true);
    if (img) { img.className = 'hero'; main.append(img); }
    if (display.actresses?.length) {
        const cast = node('div', '', 'chips cast');
        cast.append(node('span', '女优'));
        for (const person of display.actresses)
            cast.append(btn(person.title, () => openActress(person), 'tonal'));
        main.append(cast);
    }
    const actions=node('div','','row work-actions');
    if(playable.includes(r.source))actions.append(iconAction('播放','play',async()=>{
        if (r.source === 'MISSAV' && entry && !data && !entry.error) {
            await entry.job;
            if (page() !== p) return;
        }
        notice('正在解析播放地址…');await request('play',cleanRow(display));
    },'primary'));
    else if(code)actions.append(btn('查找播放来源',()=>search('WATCH',code),'primary'));
    if(code)actions.append(iconAction('跨站搜索','search',()=>search('ALL',code,r.source)));
    actions.append(iconAction(favorite(r)?'移出收藏':'收藏作品',favorite(r)?'check':'saved',()=>toggle(display)));
    if(!isLocal)actions.append(iconAction('打开原站','external',()=>request('open',cleanRow(display))));
    main.append(actions);
    if(display.description)main.append(node('h2','简介'),node('p',display.description,'panel details'));
    if(entry && !data && !entry.error)main.append(node('p','正在读取详情…','note'));
    if(data && (entry.offline || entry.refreshing))main.append(cacheNote(entry));
    if(entry?.error)main.append(node('p',entry.error.message,'note'),btn('重新读取',()=>{p.detailEntry=null;render();}));
    const related=r.source==='MISSAV' ? missAvRelated(p,display) : (display.related||[]).filter(x=>x.url!==r.url);
    if(related.length)main.append(node('h2','相关作品'),grid(related));
    else if(p.seriesEntry?.error)main.append(node('h2','相关作品'),node('p',p.seriesEntry.error.message,'note'),btn('重试',()=>{
        p.seriesEntry=null;render();
    }));
    else if(p.seriesEntry && !p.seriesEntry.data)main.append(node('p','正在查找相关作品…','note'));
}
window.resumed=()=>{
    scheduleFavoriteSync();
    if (['home','rank','results','actress','detail'].includes(page().type)) render();
};
window.addEventListener('online',()=>scheduleFavoriteSync());
function render(){
    const p = page();
    headingObserver.disconnect();
    coverObserver.disconnect();
    visibleCovers.clear();
    main.replaceChildren();
    const primary = Object.hasOwn(tabs, p.type);
    document.body.classList.toggle('secondary', !primary);
    backButton.hidden = primary;
    searchButton.hidden = !primary;
    settingsButton.hidden = !primary;
    document.querySelector('nav').hidden = !primary;
    document.querySelectorAll('nav button').forEach(button => {
        if (button.dataset.tab === p.type) button.setAttribute('aria-current', 'page');
        else button.removeAttribute('aria-current');
    });
    switch(p.type){
        case 'home':{
            title('最新作品');
            const ids=latestSources().filter(entry=>entry.visible).map(entry=>entry.id);
            if (ids.length) {
                if (!ids.includes(p.filter)) p.filter = 'ALL';
                const values = Object.fromEntries(ids.map(id => [id, sources[id]]));
                const chips = selection({ALL:'全部来源', ...values}, p.filter, '作品来源', value => {
                    if (p.filter === value) return;
                    p.filter = value;
                    if ((p.number || 1) !== 1) p.groups = null;
                    p.number = 1;
                    render();
                }, 'chips');
                main.append(chips);
                lists(p, p.filter === 'ALL' ? ids : [p.filter]);
            } else {
                main.append(emptyState('layers', '尚未开启作品来源', '选择要在探索页显示的来源。',
                    btn('设置作品来源', () => navigate({type:'settings',section:'latestSources'}), 'tonal')));
            }
            break;
        }
        case 'results':{
            title(p.excludedSource ? '跨站搜索结果' : '搜索结果');
            main.append(node('p',p.q,'metadata'));
            const ids = p.source === 'ALL' ? Object.keys(searchSources).filter(id => id !== p.excludedSource)
                : p.source === 'WATCH' ? playable.filter(id => Object.hasOwn(searchSources,id)) : [p.source];
            lists(p,ids);break;
        }
        case 'rank':{
            title('作品排行榜');p.source ||= 'JAVDB';
            const trending = p.source === 'NETFLAV';
            const available = trending ? netflavPeriods :
                studioBoards.includes(p.source) ? {weekly:'周榜',monthly:'月榜'} : periods;
            if(!available[p.period])p.period=Object.keys(available)[0];
            function resetRanking() {
                p.groups = null;
                p.rankOffsets = {};
                p.number = 1;
                render();
            }
            const board=select(boards,p.source,value=>{p.source=value;resetRanking();});
            board.setAttribute('aria-label','榜单来源');
            const label = node('label','榜单来源');
            label.htmlFor = board.id = 'rank-source';
            main.append(add(node('div','','preference panel'), label, board),
                selection(available,p.period,'榜单周期',value=>{
                    if (p.period === value) return;
                    p.period=value;resetRanking();
                },trending ? 'chips rank-months' : 'segments'));
            lists(p,[p.source]);break;
        }
        case 'detail':detail(p);break;
        case 'actress':actressPage(p);break;
        case 'saved':{
            title('我的收藏');
            p.kind ||= 'work';
            main.append(selection({work:'作品收藏',actress:'女优收藏'}, p.kind, '收藏类型', kind => {
                if (kind === p.kind) return;
                p.kind = kind;
                p.query = '';
                render();
                pageScroll.scrollTop = 0;
            }, 'segments saved-types'));
            const people = p.kind === 'actress';
            const rows = favoriteRows().filter(row => (row.kind === 'actress') === people);
            if (!rows.length) {
                main.append(people
                    ? emptyState('saved','还没有收藏女优','在作品详情中点击女优姓名，进入主页后点「收藏女优」。')
                    : emptyState('saved','还没有收藏作品','在作品详情中点「收藏作品」，即可在这里找到。'));
                break;
            }
            const filter = node('input');
            filter.type = 'search';
            filter.placeholder = people ? '按姓名或来源筛选' : '按番号、标题或来源筛选';
            filter.setAttribute('aria-label','筛选收藏');
            filter.value = p.query || '';
            const area = node('section');
            const refresh = () => {
                coverObserver.disconnect();
                visibleCovers.clear();
                p.query = filter.value;
                const q = filter.value.trim().toLowerCase();
                const matches = rows.filter(r => [r.code,r.title,sourceName(r.source)].join(' ').toLowerCase().includes(q));
                const content = matches.length ? (people ? actressGrid(matches) : grid(matches))
                    : emptyState('search','没有匹配的收藏');
                area.replaceChildren(node('h2', matches.length + (people ? ' 位女优' : ' 部作品')), content);
            };
            filter.oninput = refresh;
            main.append(searchField(filter),area);refresh();break;
        }
        case 'search':searchPage(p);break;
        case 'settings':settingsPage(p.section);break;
    }
}
render();
scheduleFavoriteSync();

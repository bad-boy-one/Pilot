'use strict';

let davBusy=false, davFeedback='';
function favoriteSyncFeedback(message){
    davFeedback=message;
    const status=document.getElementById('dav-status');
    if(status && !davBusy)status.textContent=message;
    if(favoriteViewChanged && ['saved','detail','actress'].includes(page().type))render();
    favoriteViewChanged=false;
}
function settingsPage(section){
    if(section==='appearance'){title('外观主题');appearanceSettings();return;}
    if(section==='latestSources'){title('最新作品来源');latestSourceSettings();return;}
    if(section==='proxy'){title('应用内代理');proxySettingsPage();return;}
    if(section==='dav'){title('WebDAV 同步');davSettingsPage();return;}
    if(section==='cache'){title('缓存管理');cacheSettings();return;}
    title('设置');
    function group(label, items) {
        const menu = node('ul', '', 'panel settings-menu');
        for (const [key, name, symbol, summary] of items) {
            const button = btn('', () => navigate({type:'settings', section:key}), 'settings-item');
            button.append(add(node('span','','tile-icon'), icon(symbol)), node('span', name, 'pref-name'));
            if (summary) button.append(typeof summary === 'string' ? node('small', summary) : summary);
            menu.append(add(node('li'), button));
        }
        main.append(node('h2',label), menu);
    }
    const proxyState = node('small');
    readProxySettings().then(config => {
        proxyState.textContent = config.error ? '需检查' : config.needsRefresh ? '待更新订阅' :
            config.enabled ? '已启用' : config.configured ? '已停用' : '未配置';
    }).catch(() => { proxyState.textContent = '读取失败'; });
    group('浏览', [
        ['appearance', '外观主题', 'sun', themeNames[themeMode()]],
        ['latestSources', '最新作品来源', 'layers', latestSources().filter(s => s.visible).length + ' 个已启用'],
        ['proxy', '应用内代理', 'globe', proxyState]
    ]);
    group('数据', [['cache', '缓存管理', 'layers'], ['dav', 'WebDAV 同步', 'cloud']]);
}

let proxyJob;
async function readProxySettings() {
    // Navigation can return here before an import or a node switch has finished.
    if (proxyJob) await proxyJob.catch(() => {});
    return request('proxySettings');
}

async function proxySettingsPage() {
    const panel = node('div', '正在读取代理设置…', 'proxy-settings');
    main.append(node('p', '仅代理 Pilot 内的浏览、图片加载和视频播放。WebDAV 同步和外部浏览器使用系统网络。', 'note'), panel);
    try {
        const config = await readProxySettings();
        if (panel.isConnected) show(config);
    } catch (e) {
        if (panel.isConnected) panel.replaceChildren(node('p', e.message), btn('重试', render));
    }

    function show(config) {
        const {configured, enabled, nodes, selected, updated, error, hasLink=configured, needsRefresh} = config;
        panel.replaceChildren();
        const connection = node('section', '', 'panel');
        const subscription = node('section', '', 'panel');
        const result = node('p', '', 'note'), feedback = node('p', '', 'note');
        result.setAttribute('role', 'status');
        feedback.setAttribute('role', 'status');
        async function run(method, args, status, progress) {
            if (proxyJob) return;
            const controls = panel.querySelectorAll('input, select, button');
            controls.forEach(control => control.disabled = true);
            status.textContent = progress;
            try {
                proxyJob = request(method, args);
                const next = await proxyJob;
                if (method === 'proxyRefresh' || method === 'proxyClear') scheduleSubscriptionSync();
                if (method === 'proxyTest') {
                    status.textContent = '连接成功 · ' + next.ms + ' ms';
                    return;
                }
                if (enabled || next.enabled) {
                    // Retry lists which failed on the old route when returning from settings.
                    for (const tab of Object.values(tabs)) {
                        for (const [id, entry] of Object.entries(tab.groups || {})) {
                            if (entry.error) delete tab.groups[id];
                            if (entry.offline) entry.expires = 0;
                        }
                    }
                    if (['home', 'rank'].includes(page().type)) render();
                }
                if (panel.isConnected) show(next);
            } catch (e) {
                status.textContent = e.message;
            } finally {
                proxyJob = null;
                controls.forEach(control => control.disabled = false);
            }
        }

        if (enabled || nodes.length || error) {
            panel.append(node('h2', '代理连接'), connection);
            const state = node('strong', error ? '代理异常' : enabled ? '已启用' : '已停用');
            if (enabled && !error) state.className = 'proxy-active';
            const header = add(node('div', '', 'row'), state);
            if (enabled) header.append(btn('停用代理', () =>
                run('proxyApply', {enabled:false, selected}, result, '正在停用…')));
            connection.append(header);
            if (error) connection.append(node('p', error, 'note'));
            else if (enabled && nodes[selected]) connection.append(node('p', '使用中 · ' + nodes[selected].name, 'note'));
            if (nodes.length) {
                const label = node('label', '选择节点');
                label.htmlFor = 'proxy-node';
                const choices = select(nodes.map(n => n.name + ' · ' + n.type), selected, index => {
                    result.textContent = '';
                    apply.hidden = enabled && Number(index) === selected && !error;
                });
                choices.id = label.htmlFor;
                const test = btn('测试连接', () =>
                    run('proxyTest', {selected:Number(choices.value)}, result, '正在测试所选节点…'));
                const apply = btn(enabled ? '应用节点' : '启用代理', () =>
                    run('proxyApply', {enabled:true, selected:Number(choices.value)}, result, '正在应用…'), 'primary');
                apply.hidden = enabled && !error;
                connection.append(label, choices, add(node('div', '', 'row'), test, apply));
            }
            connection.append(result);
        }

        panel.append(node('h2', '节点订阅'), subscription);
        if (needsRefresh) subscription.append(node('p', '已从 WebDAV 恢复订阅链接，点击「更新订阅」获取节点。', 'note'));
        if (configured && !hasLink && !error) subscription.append(node('p', '订阅链接已删除，本机保留原有节点。', 'note'));
        if (nodes.length) subscription.append(node('p', nodes.length + ' 个节点' +
            (updated ? ' · 更新于 ' + new Date(updated).toLocaleString('zh-CN', {hour12:false}) : ''), 'note'));
        subscription.append(node('p', '支持 AnyTLS 和 Hysteria2 节点。', 'note'));
        const label = node('label', 'HTTPS 订阅链接'), link = node('input');
        label.htmlFor = link.id = 'proxy-link';
        link.type = 'password';
        link.autocomplete = 'off';
        link.inputMode = 'url';
        link.spellcheck = false;
        link.placeholder = hasLink ? '已保存，留空更新当前订阅' : '粘贴订阅链接';
        const refresh = btn(hasLink ? '更新订阅' : '导入订阅', () => {
            const url = link.value.trim();
            if ((url || !hasLink) && !/^https:\/\/\S+$/i.test(url)) {
                feedback.textContent = '请填写 HTTPS 订阅链接';
                link.focus();
                return;
            }
            return run('proxyRefresh', {url}, feedback, '正在获取节点…');
        }, hasLink && !needsRefresh ? 'tonal' : 'primary');
        const actions = add(node('div', '', 'row'), refresh);
        subscription.append(label, link, actions, feedback);
        if (configured) {
            if (hasLink) link.oninput = () => { refresh.textContent = link.value.trim() ? '替换订阅' : '更新订阅'; };
            const confirm = node('div');
            confirm.hidden = true;
            function deleting(value) {
                confirm.hidden = !value;
                actions.hidden = label.hidden = link.hidden = value;
                feedback.textContent = '';
            }
            actions.append(btn('删除订阅', () => deleting(true)));
            confirm.append(node('p', '将停用代理并清除本机的链接和节点。若已开启订阅同步，云端链接也会删除。'),
                add(node('div', '', 'row'), btn('取消', () => deleting(false)),
                    btn('确认删除', () => run('proxyClear', {}, feedback, '正在删除…'))));
            subscription.append(confirm);
        }
    }
}

function cacheSize(bytes) {
    if (bytes < 1024) return bytes + ' B';
    if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KiB';
    return (bytes / (1024 * 1024)).toFixed(1) + ' MiB';
}

let cacheClearJob;
const cacheLabels = {
    home:'首页作品', search:'搜索结果', actress:'女优作品', details:'作品详情',
    classifications:'123AV 无码分类', covers:'普通封面和头像', images:'收藏封面和头像', rankings:'排行榜'
};
async function cacheReport(category, clearing) {
    const nativeClear = clearing && (!category || ['details','covers','images','rankings'].includes(category));
    const report = request(nativeClear ? 'clearCache' : 'cacheUsage', {category});
    const storage = async () => {
        if (clearing) await clearPageCaches(category);
        try { return await catalogDisk?.usage(); }
        catch { return null; }
    };
    const [data, disk] = await Promise.all([report, storage()]);
    return {data, disk};
}
function cacheSettings() {
    const box = node('section', '', 'panel cache-settings');
    const status = node('p', '', 'note');
    status.setAttribute('role', 'status');
    const usage = node('div');
    async function remove(category) {
        if (cacheClearJob) return;
        cacheClearJob = cacheReport(category, true).finally(() => { cacheClearJob = null; });
        await update(cacheClearJob, true);
    }
    const clear = btn('一键清理缓存', () => remove(), 'tonal');
    box.append(usage, node('p', '按缓存内容估算大小。一键清理也会清除网页资源缓存，保留作品和女优收藏。', 'note'), clear, status);
    main.append(box);

    function show({data, disk}) {
        usage.replaceChildren();
        let total = 0;
        for (const [category, label] of Object.entries(cacheLabels)) {
            const stats = disk?.[category];
            const bytes = stats?.bytes ?? data[category];
            total += bytes || 0;
            const info = node('div');
            info.append(node('span', label), node('small', bytes == null ? '磁盘缓存不可用' :
                (stats ? stats.count + ' 条 · ' : '') + cacheSize(bytes)));
            const action = btn('清理', () => remove(category));
            action.setAttribute('aria-label', '清理' + label);
            usage.append(add(node('div', '', 'cache-usage'), info, action));
        }
        usage.prepend(add(node('div', '', 'cache-usage'), node('strong', disk ? '磁盘缓存' : '图片和榜单'), node('strong', cacheSize(total))));
        usage.append(node('p', '内存中有 ' + listCache.count() + ' 个列表、' + detailCache.count() +
            ' 条详情、' + data.pages + ' 个播放页面', 'note'));
    }
    async function update(job, clearing) {
        clear.disabled = true;
        status.textContent = clearing ? '正在清理…' : '正在统计…';
        try {
            const data = await job;
            if (!box.isConnected) return;
            show(data);
            status.textContent = clearing ? '缓存已清理' : '';
        } catch (error) {
            if (!box.isConnected) return;
            usage.replaceChildren(btn('重新统计', render));
            status.textContent = (clearing ? '清理未完成：' : '统计失败：') + error.message;
        } finally { clear.disabled = false; }
    }
    update(cacheClearJob || cacheReport(), !!cacheClearJob);
}

function latestSourceSettings(){
    main.append(node('p','开启要在探索页显示的来源，用箭头调整顺序。','note'));
    const entries=latestSources(), list=node('ol','','panel settings-menu');
    main.append(list);
    function draw(){
        list.replaceChildren();
        entries.forEach((entry,index)=>{
            const name=sourceName(entry.id), line=node('li','','source-setting');
            const check=node('input');check.type='checkbox';check.checked=entry.visible;
            check.onchange=()=>{
                entry.visible=check.checked;
                write('latestSources',entries);
            };
            check.setAttribute('role','switch');
            line.append(add(node('label'),node('span',name),check));
            for(const step of [-1,1]){
                const next=index+step;
                const move=iconAction('',step<0?'up':'down',()=>{
                    [entries[index],entries[next]]=[entries[next],entries[index]];
                    write('latestSources',entries);
                    draw();
                    const row=list.children[next];
                    const buttons=row.querySelectorAll('button');
                    const sameDirection=buttons[step<0?0:1];
                    (sameDirection.disabled?row.querySelector('button:enabled'):sameDirection).focus();
                },'icon-button');
                move.disabled=next<0 || next>=entries.length;
                move.setAttribute('aria-label',(step<0?'上移':'下移')+name);
                line.append(move);
            }
            list.append(line);
        });
    }
    draw();
}

function appearanceSettings(){
    const list = node('div', '', 'panel settings-menu');
    list.setAttribute('role','group');
    list.setAttribute('aria-label','主题模式');
    for (const [mode, label] of Object.entries(themeNames)) {
        const choice = btn('', () => {
            write('theme', mode);
            applyTheme();
            update();
        }, 'theme-choice');
        choice.dataset.mode = mode;
        choice.append(add(node('span','','tile-icon'), icon({system:'system',light:'sun',dark:'moon'}[mode])),
            node('span', label, 'pref-name'), icon('check'));
        list.append(choice);
    }
    function update() {
        for (const choice of list.children) {
            choice.setAttribute('aria-pressed', String(choice.dataset.mode === themeMode()));
        }
    }
    update();
    main.append(node('h2','主题模式'),list);
}

function davSettingsPage(){
    const box=node('section','','panel dav');
    main.append(node('h2','连接设置'), box);
    if(davBusy){box.append(node('p','正在处理，请稍候…'));return;}

    box.append(node('p','正在读取连接设置…'));
    request('davSettings').then(config=>{
        if(!box.isConnected)return;
        box.replaceChildren(node('p','在各设备填写同一个 HTTPS 目录。作品和女优的收藏与取消收藏会自动同步，离线更改会在联网后补传。首次同步会导入旧版收藏。','lead'));
        function field(id,label,type,value,placeholder){
            const input=node('input');input.type=type;input.id=id;input.value=value;
            input.placeholder=placeholder;input.autocomplete='off';input.spellcheck=false;
            const caption=node('label',label);caption.htmlFor=id;box.append(caption,input);
            return input;
        }
        const dir=field('dav-directory','WebDAV 目录地址','url',config.directory,'https://example.com/dav/');
        const user=field('dav-user','用户名','text',config.username,'匿名访问可留空');
        const pass=field('dav-password','密码或应用专用密码','password','',
            config.hasPassword?'已保存，留空沿用':'匿名访问可留空');
        const subscription=node('input');
        subscription.type='checkbox';
        subscription.id='dav-subscription';
        subscription.checked=config.syncSubscription;
        const caption=node('label','同步应用内代理订阅链接');
        caption.htmlFor=subscription.id;
        caption.append(subscription);
        box.append(add(node('div','','source-setting'),caption),
            node('p','各设备使用同一 WebDAV 密码加密和恢复链接。未设密码时仅同步收藏。删除链接会同步到其他设备，节点和代理开关保留本机设置。','note'));
        const status=node('p',davFeedback,'note');status.id='dav-status';status.setAttribute('role','status');
        async function run(sync){
            if(davBusy)return;
            if(!dir.value.trim()){dir.focus();status.textContent='请填写 WebDAV 目录地址';return;}
            davBusy=true;
            const controls=[dir,user,pass,subscription,save,synchronize];
            controls.forEach(el=>el.disabled=true);
            status.textContent=sync?'正在同步…':'正在保存…';
            try{
                if(dir.value.trim()!==config.directory || user.value.trim()!==config.username || pass.value ||
                        subscription.checked!==config.syncSubscription){
                    if(favoriteSyncJob)await favoriteSyncJob.catch(()=>{});
                    config=await request('davSave',{directory:dir.value.trim(),username:user.value.trim(),
                        password:pass.value,syncSubscription:subscription.checked});
                    pass.value='';pass.placeholder=config.hasPassword?'已保存，留空沿用':'匿名访问可留空';
                }
                davFeedback=sync?syncSummary(await syncFavorites()):'连接设置已保存';
                if(!sync)scheduleFavoriteSync();
            }catch(e){davFeedback=e.message;}
            finally{
                davBusy=false;status.textContent=davFeedback;controls.forEach(el=>el.disabled=false);
                const current=page();
                if(!box.isConnected && (current.section==='dav' || ['saved','detail','actress'].includes(current.type)))render();
            }
        }
        const save=btn('保存连接',()=>run(false)), synchronize=btn('立即同步',()=>run(true),'primary');
        box.append(add(node('div','','row'),save,synchronize),status);
    }).catch(e=>{if(box.isConnected)box.replaceChildren(node('p',e.message),btn('重试',render));});
}

const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const script = fs.readFileSync(path.join(__dirname, '../../main/assets/settings.js'), 'utf8');

const empty = {configured:false, enabled:false, selected:0, nodes:[]};
const config = {...empty, configured:true, nodes:[
    {name:'One', type:'AnyTLS'}, {name:'Two', type:'Hysteria2'}
]};

async function settings(initial, handle) {
    const calls = [], syncs = [];
    function node(tag, textContent = '') {
        return {
            tag, textContent, isConnected:true, value:'', children:[],
            focus() {}, setAttribute() {},
            append(...children) { this.children.push(...children); },
            replaceChildren(...children) { this.children = children; this.textContent = ''; },
            querySelectorAll() {
                return this.children.filter(x => !x.hidden).flatMap(x => [x, ...x.querySelectorAll()]);
            }
        };
    }
    const main = node('main');
    const groups = {failed:{error:Error('offline')}, cached:{offline:true, expires:100}, good:{data:{}}};
    const app = vm.createContext({
        scheduleSubscriptionSync:() => syncs.push(calls.at(-1)[0]),
        main, node, tabs:{home:{groups}}, page:() => ({type:'settings'}), render() {},
        add:(parent, ...children) => { parent.append(...children); return parent; },
        btn:(title, click) => Object.assign(node('button', title), {click}),
        select:(_, value, change) => Object.assign(node('select'), {
            value, choose(i) { this.value = String(i); change(this.value); }
        }),
        request:async (method, args) => {
            if (method === 'proxySettings') return initial;
            calls.push([method, structuredClone(args)]);
            return handle(method, args);
        }
    });
    vm.runInContext(script, app);
    await app.proxySettingsPage();
    const find = key => main.querySelectorAll().find(x => x.textContent === key || x.id === key);
    return {find, calls, groups, syncs, click:key => find(key).click()};
}

test('keeps the subscription masked, tests the draft node and applies only on confirmation', async () => {
    const {find, calls, click, groups, syncs} = await settings(empty, (method, args) =>
        method === 'proxyTest' ? {ms:40} : method === 'proxyApply' ? {...config, ...args} : config);
    const link = find('proxy-link');
    assert.equal(link.type, 'password');
    assert.equal(link.autocomplete, 'off');
    link.value = 'http://example.invalid/sub';
    await click('导入订阅');
    assert.equal(calls.length, 0);
    link.value = 'https://example.invalid/sub';
    await click('导入订阅');
    assert.equal(find('proxy-link').value, '');
    find('proxy-node').choose(1);
    await click('测试连接');
    assert.ok(find('连接成功 · 40 ms'));
    assert.ok(find('已停用'));
    assert.ok(groups.failed);
    await click('启用代理');
    assert.ok(find('使用中 · Two'));
    assert.equal(groups.failed, undefined);
    assert.equal(groups.cached.expires, 0);
    assert.ok(groups.good);
    find('proxy-node').choose(0);
    await click('应用节点');
    await click('停用代理');
    assert.deepEqual(syncs, ['proxyRefresh']);
    assert.deepEqual(calls, [
        ['proxyRefresh', {url:link.value}], ['proxyTest', {selected:1}],
        ['proxyApply', {enabled:true, selected:1}], ['proxyApply', {enabled:true, selected:0}],
        ['proxyApply', {enabled:false, selected:0}]
    ]);
});

test('retains the current configuration on refresh failure and requires confirmation to clear', async () => {
    const {find, calls, click, syncs} = await settings({...config, enabled:true}, method => {
        if (method === 'proxyRefresh') throw Error('更新失败');
        return empty;
    });
    await click('更新订阅');
    assert.ok(find('更新失败'));
    assert.ok(find('使用中 · One'));
    assert.equal(find('删除订阅').disabled, false);
    await click('删除订阅');
    await click('取消');
    assert.deepEqual(calls, [['proxyRefresh', {url:''}]]);
    await click('删除订阅');
    await click('确认删除');
    assert.deepEqual(syncs, ['proxyClear']);
    assert.deepEqual(calls.at(-1), ['proxyClear', {}]);
    assert.ok(find('导入订阅'));
});

test('restored links stay masked and require a refresh before nodes are available', async () => {
    const {find, calls, click} = await settings({...empty,configured:true,hasLink:true,needsRefresh:true}, () => config);
    assert.equal(find('proxy-link').value, '');
    assert.equal(find('启用代理'), undefined);
    assert.deepEqual(calls, []);
    await click('更新订阅');
    assert.deepEqual(calls, [['proxyRefresh', {url:''}]]);
    assert.ok(find('启用代理'));
});

// AI 动作名纠正：只在有原生桥 + 有 Key 时动手；结果必须过动作库白名单；任何失败都静默回落规则
const fs = require('fs');
const path = require('path');
const test = require('node:test');
const assert = require('node:assert');

const HTML = path.join(__dirname, '..', 'index.html');

function load(win, state) {
  const src = fs.readFileSync(HTML, 'utf8');
  const A = '/*<<EX_LIB>>*/', B = '/*<</EX_LIB>>*/';
  const C = '/*<<SEM_FIX>>*/', D = '/*<</SEM_FIX>>*/';
  const a = src.indexOf(A), b = src.indexOf(B);
  const c = src.indexOf(C), d = src.indexOf(D);
  assert.ok(a > -1 && b > a, '找不到 EX_LIB 标记块');
  assert.ok(c > -1 && d > c, '找不到 SEM_FIX 标记块');
  const code = src.slice(a + A.length, b) + '\n' + src.slice(c + C.length, d);
  const fn = new Function('window', 'state', code +
    '\nreturn { aiFix, aiCollect, aiParseMatches, aiBuildMessages, aiNow, LIB_NAMES, PART_ONLY };');
  return fn(win || {}, state || {});
}

function days(names) {
  return [{ dow: 1, name: '推日', sub: '胸', ex: names.map(n => ({ n: n, s: '', r: '', t: '' })) }];
}

/* 假桥：把收到的 body 记下来，用 ok(content) 回灌 */
function fakeBridge(makeContent) {
  const seen = { calls: 0, body: null, key: null, cid: null };
  const b = {
    aiChat(key, body, cid) {
      seen.calls++; seen.body = JSON.parse(body); seen.key = key; seen.cid = cid;
      const content = makeContent(seen.body);
      setTimeout(() => win.__aiFix(cid, JSON.stringify({ ok: true, content })), 5);
    }
  };
  const win = { TrainApp: b };
  return { b, win, seen };
}

test('没有原生桥（网页版）时直接返回 0，什么都不发', async () => {
  const api = load({}, {});
  const d = days(['某某推举']);
  assert.equal(await api.aiFix(d, { key: 'k' }), 0);
  assert.equal(d[0].ex[0].n, '某某推举');
});

test('没填 Key 时不动，也不碰网络', async () => {
  let calls = 0;
  const api = load({ TrainApp: { aiChat: () => { calls++; } } }, {});
  const d = days(['某某推举']);
  assert.equal(await api.aiFix(d, { key: '' }), 0);
  assert.equal(calls, 0);
  assert.equal(d[0].ex[0].n, '某某推举');
});

test('开关关掉时不动', async () => {
  let calls = 0;
  const api = load({ TrainApp: { aiChat: () => { calls++; } } }, { aiOn: false });
  assert.equal(await api.aiFix(days(['某某推举']), { key: 'k' }), 0);
  assert.equal(calls, 0);
});

test('模型给出库里名字时改名，并补上组次和要点', async () => {
  const { win, seen } = fakeBridge(() =>
    '```json\n{"r":[{"i":"0","m":"杠铃深蹲"},{"i":"1","m":"引体向上"}]}\n```');
  const api = load(win, {});
  const d = days(['史密斯深蹲', '高位下拉或引体向上', '杠铃卧推']);
  const fixed = await api.aiFix(d, { key: 'k' });
  assert.equal(fixed, 2, '应正好纠正 2 条');
  assert.equal(seen.calls, 1, '一次导入只该发一次请求');
  assert.equal(seen.key, 'k');
  assert.equal(d[0].ex[0].n, '杠铃深蹲');
  assert.ok(d[0].ex[0].s, '库里已有组次应补上：' + JSON.stringify(d[0].ex[0]));
  assert.ok(d[0].ex[0].t, '要点也该补上');
  assert.equal(d[0].ex[1].n, '引体向上');
  assert.equal(d[0].ex[2].n, '杠铃卧推', '本来就是库里的名字，不该送出去');
  // body 里只带了待归一的 2 条，且 id 是字符串
  const user = seen.body.messages[1].content;
  assert.ok(user.includes('"0":"史密斯深蹲"'), '待归一应以字符串 id 传：' + user);
  const pending = user.slice(user.indexOf('待归一'));
  assert.ok(!pending.includes('杠铃卧推'), '库里的名字不该出现在待归一里：' + pending);
  assert.equal(seen.body.temperature, undefined, '温度由原生侧固定为 0');
});

test('原始组次已识别时不被库里覆盖', async () => {
  const { win } = fakeBridge(() => '{"r":[{"i":"0","m":"杠铃深蹲"}]}');
  const api = load(win, {});
  const d = days(['史密斯深蹲']);
  d[0].ex[0].s = '5 组 × 5 次';
  assert.equal(await api.aiFix(d, { key: 'k' }), 1);
  assert.equal(d[0].ex[0].n, '杠铃深蹲');
  assert.equal(d[0].ex[0].s, '5 组 × 5 次');
});

test('只写部位、单字母的跳过，一条不剩就不发请求', async () => {
  let calls = 0;
  const api = load({ TrainApp: { aiChat: () => { calls++; } } }, {});
  const d = days(['背', '胸', '腿日', '核心', 'A']);
  assert.equal(await api.aiFix(d, { key: 'k' }), 0);
  assert.equal(calls, 0);
});

test('白名单：库里没有的名字、"m" 这种垃圾答案、越界 id 全部丢掉', async () => {
  const { win } = fakeBridge(() =>
    '{"r":[{"i":"0","m":"m"},{"i":"1","m":"史密斯机推胸"},{"i":"99","m":"杠铃深蹲"},{"i":"x","m":"腿举"},{"i":2,"m":"绳索下压"}]}');
  const api = load(win, {});
  const d = days(['史密斯机推胸', '农夫行走', '绳索下压三头']);
  const fixed = await api.aiFix(d, { key: 'k' });
  assert.equal(fixed, 1, '只有第 3 条是有效答案');
  assert.equal(d[0].ex[0].n, '史密斯机推胸', '模型瞎写的名字不该落库');
  assert.equal(d[0].ex[1].n, '农夫行走');
  assert.equal(d[0].ex[2].n, '绳索下压');
});

test('返回内容不是 JSON（比如模型开始聊天）时安静回落', async () => {
  const { win } = fakeBridge(() => '抱歉，我无法完成这个请求。');
  const api = load(win, {});
  const d = days(['史密斯深蹲']);
  assert.equal(await api.aiFix(d, { key: 'k' }), 0);
  assert.equal(d[0].ex[0].n, '史密斯深蹲');
});

test('原生报错（ok:false）时回落为 0', async () => {
  const win = {
    TrainApp: {
      aiChat: (k, b, cid) => setTimeout(() => win.__aiFix(cid, '{"ok":false,"err":"http429"}'), 5)
    }
  };
  const api = load(win, {});
  assert.equal(await api.aiFix(days(['史密斯深蹲']), { key: 'k' }), 0);
});

test('超时未回灌时 resolve 0，不卡住导入', async () => {
  const api = load({ TrainApp: { aiChat: () => { /* 永不回调 */ } } }, {});
  const d = days(['史密斯深蹲']);
  const t0 = Date.now();
  assert.equal(await api.aiFix(d, { key: 'k', timeout: 60 }), 0);
  assert.ok(Date.now() - t0 < 1000, '应该按 timeout 及时返回');
  assert.equal(d[0].ex[0].n, '史密斯深蹲');
});

test('同一个回调 id 只处理一次（重复回灌不重复改名）', async () => {
  let cid = null;
  const win = {
    TrainApp: {
      aiChat: (k, b, id) => {
        cid = id;
        setTimeout(() => win.__aiFix(id, '{"ok":true,"content":"{\\"r\\":[{\\"i\\":\\"0\\",\\"m\\":\\"杠铃深蹲\\"}]}"}'), 5);
      }
    }
  };
  const api = load(win, {});
  const d = days(['史密斯深蹲']);
  assert.equal(await api.aiFix(d, { key: 'k' }), 1);
  win.__aiFix(cid, '{"ok":true,"content":"{\\"r\\":[{\\"i\\":\\"0\\",\\"m\\":\\"腿举\\"}]}"}');
  await new Promise(r => setTimeout(r, 20));
  assert.equal(d[0].ex[0].n, '杠铃深蹲', 'settled 之后不该再改');
});

test('prompt 里带了整份动作库，且要求原样回传 id', () => {
  const api = load({}, {});
  const msgs = api.aiBuildMessages(['史密斯深蹲']);
  assert.equal(msgs.length, 2);
  assert.ok(msgs[0].content.includes('只能从动作库里原样选一条'));
  api.LIB_NAMES.list.forEach(n => assert.ok(msgs[1].content.includes(n), '缺动作：' + n));
  assert.ok(msgs[1].content.includes('"0":"史密斯深蹲"'));
});

test('动作库 26 条，名字唯一', () => {
  const api = load({}, {});
  assert.equal(api.LIB_NAMES.list.length, 26);
  assert.equal(new Set(api.LIB_NAMES.list).size, 26);
  assert.equal(api.LIB_NAMES.map['杠铃深蹲'].n, '杠铃深蹲');
});

test('默认模型是免费的 glm-4-flash-250414，Key 默认空', () => {
  const api = load({}, {});
  const cfg = api.aiNow();
  assert.equal(cfg.model, 'glm-4-flash-250414');
  assert.equal(cfg.key, '');
  assert.equal(cfg.on, true);
  assert.equal(api.aiNow({ model: 'glm-4.5-flash' }).model, 'glm-4.5-flash');
});

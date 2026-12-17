// 本地小模型校正：只在有原生桥时动手，认不准的名字对齐到动作库，部位词不动
const fs = require('fs');
const path = require('path');
const test = require('node:test');
const assert = require('node:assert');

const HTML = path.join(__dirname, '..', 'index.html');

function load(win) {
  const src = fs.readFileSync(HTML, 'utf8');
  const A = '/*<<EX_LIB>>*/', B = '/*<</EX_LIB>>*/';
  const C = '/*<<SEM_FIX>>*/', D = '/*<</SEM_FIX>>*/';
  const a = src.indexOf(A), b = src.indexOf(B);
  const c = src.indexOf(C), d = src.indexOf(D);
  assert.ok(a > -1 && b > a, '找不到 EX_LIB 标记块');
  assert.ok(c > -1 && d > c, '找不到 SEM_FIX 标记块');
  const code = src.slice(a + A.length, b) + '\n' + src.slice(c + C.length, d);
  const fn = new Function('window', code + '\nreturn { semanticFix, semReady, semEnsureReady, LIB_NAMES, PART_ONLY };');
  return fn(win || {});
}

function days(names) {
  return [{ dow: 1, name: '推日', sub: '胸', ex: names.map(n => ({ n: n, s: '', r: '', t: '' })) }];
}

test('没有原生桥时完全不动（网页版行为不变）', () => {
  const api = load({});
  const d = days(['某某推举', '引体']);
  assert.equal(api.semanticFix(d), 0);
  assert.equal(d[0].ex[0].n, '某某推举');
});

test('模型没就绪时也不动', () => {
  let called = 0;
  const api = load({ TrainApp: { matchActions: () => { called++; return '[]'; }, modelReady: () => '0' } });
  const d = days(['某某推举']);
  assert.equal(api.semanticFix(d), 0);
  assert.equal(called, 0, '模型没就绪不该白调');
});

test('认不准的名字对齐到库里，并补上组次和要点', () => {
  const api = load({
    TrainApp: {
      modelReady: () => '1',
      matchActions: json => {
        const arr = JSON.parse(json);
        const out = [];
        arr.forEach((nm, i) => {
          if (/史密斯深蹲/.test(nm)) out.push({ i: i, match: '杠铃深蹲', score: 0.71 });
          if (/高位下拉或引体/.test(nm)) out.push({ i: i, match: '引体向上', score: 0.84 });
        });
        return JSON.stringify(out);
      }
    }
  });
  const d = days(['史密斯深蹲', '高位下拉或引体向上', '杠铃卧推']);
  const fixed = api.semanticFix(d);
  assert.equal(fixed, 2, '应该正好校正 2 条');
  assert.equal(d[0].ex[0].n, '杠铃深蹲');
  assert.ok(d[0].ex[0].s, '库里已有组次，应该补上：' + JSON.stringify(d[0].ex[0]));
  assert.ok(d[0].ex[0].t, '要点也该补上');
  assert.equal(d[0].ex[1].n, '引体向上');
  assert.equal(d[0].ex[2].n, '杠铃卧推', '本来就是库里的名字，不该被送去匹配');
});

test('原始组次已识别时不被库里的覆盖', () => {
  const api = load({
    TrainApp: {
      modelReady: () => '1',
      matchActions: () => JSON.stringify([{ i: 0, match: '杠铃深蹲', score: 0.9 }])
    }
  });
  const d = days(['史密斯深蹲']);
  d[0].ex[0].s = '5 组 × 5 次';
  api.semanticFix(d);
  assert.equal(d[0].ex[0].n, '杠铃深蹲');
  assert.equal(d[0].ex[0].s, '5 组 × 5 次');
});

test('只写部位的词不交给模型，长度不足的也跳过', () => {
  let sent = null;
  const api = load({
    TrainApp: {
      modelReady: () => '1',
      matchActions: json => { sent = JSON.parse(json); return '[]'; }
    }
  });
  const d = days(['背', '胸', '腿日', '核心', 'A']);
  api.semanticFix(d);
  assert.equal(sent, null, '一条都没剩下时不该调用模型：' + JSON.stringify(sent));
});

test('动作库有 26 条，名字唯一', () => {
  const api = load({});
  assert.equal(api.LIB_NAMES.list.length, 26);
  assert.equal(new Set(api.LIB_NAMES.list).size, 26);
  assert.equal(api.LIB_NAMES.map['杠铃深蹲'].n, '杠铃深蹲');
});

test('模型没加载时，只有被唤起才 startModel，就绪后回调一次', async () => {
  let starts = 0, ready = false, doneCount = 0;
  const api = load({
    TrainApp: {
      modelReady: () => (ready ? '1' : '0'),
      startModel: () => { starts++; setTimeout(() => { ready = true; }, 30); },
      matchActions: () => '[]'
    }
  });
  assert.equal(api.semReady(), false);
  const ok = await new Promise(res => api.semEnsureReady(v => { doneCount++; res(v); }));
  assert.equal(ok, true, '加载成功应该回调 true');
  assert.equal(starts, 1, 'startModel 只该调一次');
  assert.equal(doneCount, 1, '回调只该触发一次');
});

test('模型已就绪时不再重复启动', () => {
  let starts = 0;
  const api = load({
    TrainApp: { modelReady: () => '1', startModel: () => { starts++; }, matchActions: () => '[]' }
  });
  let got = null;
  api.semEnsureReady(v => { got = v; });
  assert.equal(got, true, '已就绪应该同步回调 true');
  assert.equal(starts, 0, '不该再启动');
});

test('没有原生桥时（网页版）直接回调 false，什么也不加载', () => {
  const api = load({});
  let got = null, calls = 0;
  api.semEnsureReady(v => { got = v; calls++; });
  assert.equal(got, false);
  assert.equal(calls, 1);
});

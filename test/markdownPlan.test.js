// Markdown 风格的计划（**加粗**、# 标题、- 列表）不能把符号带进动作名
const fs = require('fs');
const path = require('path');
const test = require('node:test');
const assert = require('node:assert');

const HTML = path.join(__dirname, '..', 'index.html');

function load() {
  const src = fs.readFileSync(HTML, 'utf8');
  const i = src.indexOf('/*<<PLAN_PARSER>>*/'), j = src.indexOf('/*<</PLAN_PARSER>>*/');
  assert.ok(i > -1 && j > i, '找不到 PLAN_PARSER 标记块');
  return new Function(src.slice(i + 19, j) + '\nreturn { parsePlanText };')();
}

const MD_PLAN = `**训练日 · 周二 拉日**
背阔肌、斜方/菱形肌、后束、肱二头

**高位下拉或引体向上**
4组 × 8~12次
（下拉至锁骨或上胸位置，背部主导发力）

**坐姿划船或杠铃划船**
4组 × 8~12次
（肩胛骨先回缩再拉向腹部）

**直臂下压或单臂哑铃划船**
3组 × 10~12次
（孤立背阔肌，减少二头肌过早力竭）

**反向蝴蝶机或俯身侧平举**
3组 × 12~15次`;

const MD_LIST = `# 周一 推日
- 杠铃卧推 4组×8次 组间休息 120秒
- 上斜哑铃卧推 3×10
- 绳索下压 3组12次 60秒

## 周二 休息`;

test('** 加粗符号不能进动作名和标题', () => {
  const { parsePlanText } = load();
  const r = parsePlanText(MD_PLAN);
  assert.ok(r.ok, '这份计划应该能被识别');
  const d = r.days[0];
  assert.ok(!/\*/.test(d.name), '标题里还留着星号：' + d.name);
  assert.match(d.name, /拉日/, '标题应该认出拉日：' + d.name);
  assert.match(d.sub || '', /背阔肌/, '标题下面那行部位应该进副标题：' + d.sub);
  const names = d.ex.map(e => e.n);
  names.forEach(n => {
    assert.ok(!/[*#`_]/.test(n), '动作名里还留着符号：' + n);
    assert.ok(n.replace(/[^\u4e00-\u9fa5A-Za-z0-9]/g, '').length >= 2, '动作名是空的/只有符号：' + JSON.stringify(n));
  });
  assert.ok(names.some(n => /高位下拉/.test(n)), '没认出高位下拉：' + names.join(' / '));
  assert.ok(names.some(n => /划船/.test(n)), '没认出划船：' + names.join(' / '));
  d.ex.forEach(e => assert.ok(!/\*/.test(e.t || ''), '要点里还有星号：' + e.t));
});

test('# 标题和 - 列表也要清洗，空行不产生空动作', () => {
  const { parsePlanText } = load();
  const r = parsePlanText(MD_LIST);
  assert.ok(r.ok);
  const d = r.days[0];
  assert.match(d.name, /推日/, '标题应该是推日：' + d.name);
  const names = d.ex.map(e => e.n);
  assert.equal(names.length, 3, '应该正好 3 个动作：' + names.join(' / '));
  assert.match(names[0], /^杠铃卧推/, '列表符号没剥掉：' + names[0]);
  d.ex.forEach(e => assert.ok(e.n.replace(/[^\u4e00-\u9fa5A-Za-z0-9]/g, '').length >= 2, '空动作：' + JSON.stringify(e.n)));
  assert.equal(r.days.filter(x => x.dow === 2).length, 0, '周二休息不该进训练日');
});

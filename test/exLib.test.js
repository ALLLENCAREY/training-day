// 按部位补动作的测试：从 web/训练日.html 抽 EX_LIB 标记块执行
const fs = require('fs');
const path = require('path');
const test = require('node:test');
const assert = require('node:assert');

const HTML = path.join(__dirname, '..', 'index.html');

function slice(startMark, endMark) {
  const src = fs.readFileSync(HTML, 'utf8');
  const i = src.indexOf(startMark), j = src.indexOf(endMark);
  assert.ok(i > -1 && j > i, '训练日.html 里找不到 ' + startMark + ' 标记块');
  return src.slice(i + startMark.length, j);
}

function load() {
  const parserCode = slice('/*<<PLAN_PARSER>>*/', '/*<</PLAN_PARSER>>*/');
  const libCode = slice('/*<<EX_LIB>>*/', '/*<</EX_LIB>>*/');
  const fn = new Function(parserCode + '\n' + libCode + '\nreturn { parsePlanText, fillPlan, EX_LIB };');
  return fn();
}

const USER_TABLE =
  'Day 1推日（胸、肩前/中束、肱三头）建立上肢推力与胸肩厚度复合动作 2～3 分钟，孤立动作 60～90 秒' +
  'Day 2拉日（背阔肌、斜方/菱形肌、后束、肱二头）提升背部宽度与厚度及拉起力量复合动作 2～3 分钟，孤立动作 60～90 秒' +
  'Day 3腿日（股四头肌、腘绳肌、臀大肌、小腿）下肢力量与肌肥大基础复合动作 2.5～3 分钟，孤立动作 60～90 秒' +
  'Day 4休息日 1中枢神经与肌纤维修复，可做 20～30 分钟轻度散步—' +
  'Day 5上肢综合日（胸背平衡 + 肩臂补充）补齐弱项、提升高频刺激总量60～120 秒' +
  'Day 6下肢后链与核心日（臀腿后侧 + 腹肌/核心）强化髋铰链与躯干稳定性90～150 秒' +
  'Day 7休息日 2全面恢复，为下周训练蓄力—。';

const AI_PLAN = `Day 1 推日
1. 杠铃卧推 4组×8次 组间休息 120秒 · 肩胛收紧，下放触碰胸线
2. 上斜哑铃卧推 3×10 · 靠背 30 度
3. 绳索下压 3组12次 60秒
Day 2 休息`;

test('只有周框架的计划：每天都能补出可打勾的动作', () => {
  const { parsePlanText, fillPlan } = load();
  const r = parsePlanText(USER_TABLE);
  assert.ok(r.ok, '框架计划应能被识别');
  const plan = r.days.map(d => ({ dow: d.dow, name: d.name, sub: d.sub, restNote: d.restNote, ex: d.ex }));
  const added = fillPlan(plan);
  assert.equal(plan.length, 5, '应识别 5 个训练日');
  plan.forEach(d => {
    assert.ok(d.ex.length >= 3, d.name + ' 补出来的动作太少：' + d.ex.length);
    assert.ok(d.ex.length <= 6, d.name + ' 动作太多，一天练不完：' + d.ex.length);
    d.ex.forEach(e => {
      assert.ok(e.n && e.n.length >= 2, '动作名缺失');
      assert.ok(/组/.test(e.s), '组次缺失：' + JSON.stringify(e));
      assert.ok(!!e.r, '组间休息缺失：' + e.n);
    });
    const names = d.ex.map(e => e.n);
    assert.equal(new Set(names).size, names.length, d.name + ' 有重复动作');
  });
  assert.ok(added > 0, '应该返回补了多少个动作');
});

test('补出来的动作要贴着部位走', () => {
  const { parsePlanText, fillPlan } = load();
  const plan = parsePlanText(USER_TABLE).days.map(d => ({ dow: d.dow, name: d.name, sub: d.sub, restNote: d.restNote, ex: d.ex }));
  fillPlan(plan);
  const get = dow => plan.find(d => d.dow === dow).ex.map(e => e.n).join('|');
  assert.match(get(1), /卧推/, '推日应该有卧推类');
  assert.match(get(1), /三头|下压|臂屈伸/, '推日应该带上三头');
  assert.match(get(2), /下拉|引体|划船/, '拉日应该是背');
  assert.match(get(2), /弯举/, '拉日应该带上二头');
  assert.match(get(3), /深蹲|腿举/, '腿日应该有大腿复合动作');
  assert.match(get(3), /硬拉|腿弯举/, '腿日应该带上腘绳');
  assert.match(get(3), /提踵/, '腿日应该带上小腿');
  assert.match(get(6), /臀|硬拉|分腿蹲/, '后链日应该有髋主导动作');
  assert.match(get(6), /平板|举腿|卷腹|死虫/, '后链日应该有核心动作');
});

test('组间休息从计划里的说明继承（复合/孤立分开）', () => {
  const { parsePlanText, fillPlan } = load();
  const plan = parsePlanText(USER_TABLE).days.map(d => ({ dow: d.dow, name: d.name, sub: d.sub, restNote: d.restNote, ex: d.ex }));
  fillPlan(plan);
  const d1 = plan.find(d => d.dow === 1);
  const rests = new Set(d1.ex.map(e => e.r));
  assert.ok(rests.has('2～3 分钟') || rests.has('2~3 分钟'), '复合动作应继承 2～3 分钟：' + [...rests].join(','));
  assert.ok(rests.has('60～90 秒') || rests.has('60~90 秒'), '孤立动作应继承 60～90 秒');
  const d5 = plan.find(d => d.dow === 5);
  assert.ok(d5.ex.every(e => /60|120/.test(e.r)), '只有一段休息说明时全部继承');
});

test('已经有动作的计划不动它', () => {
  const { parsePlanText, fillPlan } = load();
  const plan = parsePlanText(AI_PLAN).days.map(d => ({ dow: d.dow, name: d.name, sub: d.sub, restNote: d.restNote, ex: d.ex }));
  const before = plan[0].ex.map(e => e.n).join('|');
  const added = fillPlan(plan);
  assert.equal(plan[0].ex.map(e => e.n).join('|'), before, '已有动作被改写了');
  assert.equal(added, 0, '不该补任何东西');
});

test('休息日不会被补动作', () => {
  const { parsePlanText, fillPlan } = load();
  const plan = parsePlanText(USER_TABLE).days.map(d => ({ dow: d.dow, name: d.name, sub: d.sub, restNote: d.restNote, ex: d.ex }));
  fillPlan(plan);
  assert.equal(plan.filter(d => d.dow === 4 || d.dow === 0).length, 0, '休息日不该出现在计划里');
});

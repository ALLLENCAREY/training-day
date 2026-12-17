// 计划解析器测试：从 web/训练日.html 中提取带标记的解析器源码后直接执行，
// 保证测的就是最终发出去的那份代码。
const fs = require('fs');
const path = require('path');
const test = require('node:test');
const assert = require('node:assert');

const HTML = path.join(__dirname, '..', 'index.html');
const START = '/*<<PLAN_PARSER>>*/';
const END = '/*<</PLAN_PARSER>>*/';

function loadParser() {
  const src = fs.readFileSync(HTML, 'utf8');
  const i = src.indexOf(START);
  const j = src.indexOf(END);
  assert.ok(i > -1 && j > i, '训练日.html 里找不到 PLAN_PARSER 标记块');
  const code = src.slice(i + START.length, j);
  const fn = new Function(code + '\nreturn { parsePlanText, DAY_RE };');
  return fn();
}

// 用户真实粘贴的那段（表格被压成一行，中间没有换行）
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
Day 2 拉日
1. 引体向上 4×6
2. 坐姿划船 3×12 90秒
Day 3 休息
Day 4 腿日
1. 高脚杯深蹲 3×10
2. 罗马尼亚硬拉 3组×10次`;

test('用户真实表格：7 天切成 5 练 2 休，主题与部位正确', () => {
  const { parsePlanText } = loadParser();
  const r = parsePlanText(USER_TABLE);
  assert.strictEqual(r.ok, true, '应识别成功');
  assert.strictEqual(r.days.length, 5, '应有 5 个训练日');
  assert.deepStrictEqual(r.rest, [4, 7 % 7 === 0 ? 0 : 7], '周四与周日应为休息日');
  const byDow = {};
  r.days.forEach(d => { byDow[d.dow] = d; });
  assert.ok(byDow[1], '周一应为训练日');
  assert.match(byDow[1].name, /推日/);
  assert.match(byDow[1].sub, /胸/);
  assert.match(byDow[2].name, /拉日/);
  assert.match(byDow[3].name, /腿日/);
  assert.match(byDow[5].name, /上肢综合/);
  assert.match(byDow[6].name, /下肢后链/);
});

test('用户真实表格：组间休息不能被识别成动作，动作数应为 0', () => {
  const { parsePlanText } = loadParser();
  const r = parsePlanText(USER_TABLE);
  const total = r.days.reduce((n, d) => n + d.ex.length, 0);
  assert.strictEqual(total, 0, '这段只有周框架没有动作，不该凭空造出动作');
});

test('AI 长文：动作名、组次、组间休息、要点都要抽对', () => {
  const { parsePlanText } = loadParser();
  const r = parsePlanText(AI_PLAN);
  assert.strictEqual(r.ok, true);
  const d1 = r.days.find(d => d.dow === 1);
  assert.strictEqual(d1.ex.length, 3);
  assert.strictEqual(d1.ex[0].n, '杠铃卧推');
  assert.strictEqual(d1.ex[0].s, '4 组 × 8 次');
  assert.strictEqual(d1.ex[0].r, '120 秒');
  assert.match(d1.ex[0].t, /肩胛收紧/);
  assert.strictEqual(d1.ex[1].s, '3 组 × 10 次');
  assert.match(d1.ex[2].s, /3 组 × 12 次/);
});

test('AI 长文：Day 3 休息 应判为休息日，不混进训练日', () => {
  const { parsePlanText } = loadParser();
  const r = parsePlanText(AI_PLAN);
  assert.ok(r.rest.indexOf(3) > -1, '周三应是休息日');
  assert.ok(!r.days.some(d => d.dow === 3), '周三不该出现在训练日里');
});

test('各种组次写法都能认：3-4组 / 8~12次 / 4 组 × 8 次 / AMRAP', () => {
  const { parsePlanText } = loadParser();
  const r = parsePlanText(`周一 胸
卧推 3-4组 8~12次
飞鸟 4 组 × 8 次
双杠臂屈伸 AMRAP`);
  const d = r.days.find(x => x.dow === 1);
  assert.strictEqual(d.ex.length, 3);
  assert.match(d.ex[0].s, /3-4 组/);
  assert.match(d.ex[1].s, /4 组 × 8 次/);
  assert.match(d.ex[2].s, /AMRAP/i);
});

test('乱格式（无标点、无序号）不崩，能抽到动作', () => {
  const { parsePlanText } = loadParser();
  const r = parsePlanText('周一胸\n卧推4x8\n飞鸟3x12\n周三背\n下拉4x10');
  assert.strictEqual(r.ok, true);
  const d1 = r.days.find(x => x.dow === 1);
  const d3 = r.days.find(x => x.dow === 3);
  assert.strictEqual(d1.ex.length, 2);
  assert.strictEqual(d3.ex.length, 1);
});

test('空文本：不认，且不产出任何天', () => {
  const { parsePlanText } = loadParser();
  const r = parsePlanText('   \n  ');
  assert.strictEqual(r.ok, false);
  assert.strictEqual(r.days.length, 0);
});

test('无关文本：不认，避免把随手粘的话写成计划', () => {
  const { parsePlanText } = loadParser();
  const r = parsePlanText('今天天气不错，出去走走吧。晚上想吃火锅。');
  assert.strictEqual(r.ok, false);
  assert.strictEqual(r.days.length, 0);
});

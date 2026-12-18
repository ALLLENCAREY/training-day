# 训练日 · Training Day

一个**单文件**的健身训练计划 App：一个 `.html` 打开就能用，不联网、不要账号、数据只存在本机。

为手机竖屏设计（也适配桌面），核心是把手上的训练计划变成「今天该练什么、一组做完打个勾」的极简流程。

> **源码公开，但不是开源项目**：许可为 PolyForm Noncommercial 1.0.0——可自由查看、学习、修改、自用、免费分享，**禁止出售或以软件副本获取经济收益**。详见 [LICENSE](./LICENSE) 与 [中文对照](./LICENSE.zh.md)。

## 在线预览

**<https://redivecarey.github.io/training-day/>**

手机浏览器直接打开就能用，不用装任何东西；想要原生 App 的体验就下下面的 APK。

## 特性

- **单文件零依赖**：所有 HTML/CSS/JS 内联在 `index.html` 里，双击即用，可以直接丢手机浏览器或打包成 App 壳。
- **训练计划**：按周编排，每天若干动作，标明组数、次数/时长、组间休息与动作要领。
- **粘贴导入**：把教练发的文字计划整段粘进去，自动拆成「周几练什么、每个动作几组几次」，支持 Markdown 符号、时长、部位补全。
- **今日视图**：只显示今天的计划，动作逐条勾选，进度环实时反馈，意外点击也不会丢数据。
- **本周 / 记录**：按周查看安排，历史打卡留痕，支持清空当前计划的打卡记录。
- **自动休息计时**：送组间休息倒计时，切后台也能校准回来。
- **两套皮肤**：Material（`Google`，纸面 + 柔光）与 Frosted（`APPLE`，磨砂玻璃 + 大圆角），一键切换，跟随系统深浅色。
- **本地优先**：`localStorage` 持久化，刷新不丢；没有任何请求发出去。

## 使用

### 装 APK（安卓手机）

到 [Releases](../../releases) 下载 `training-day-x.y.z.apk`，传到手机安装即可（首次需允许「安装未知来源应用」）。

包名 `xyz.huangzhihui.trainingday`，minSdk 24（Android 7.0 起），targetSdk 34，只有约 45 KB，**不申请任何权限、不联网**。

### 网页版

```text
直接用浏览器打开 index.html
```

想挂到网上：

1. 仓库 Settings → Pages → Source 选 `main` 分支根目录。
2. 打开 `https://<你的用户名>.github.io/<仓库名>/`。

手机使用建议把页面「添加到主屏幕」，配合 Safari / Chrome 全屏运行，观感接近原生。

## 自己打 APK

安卓壳在 `android/`，**不用 Gradle**，一条命令出包：

```powershell
# 需要 JDK 17 + Android SDK（build-tools;34.0.0、platforms;android-34）
$env:ANDROID_SDK = "C:\Android\sdk"
$env:JAVA_HOME   = "C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot"
pwsh -File android/build.ps1
```

产物在 `dist/training-day-1.0.0.apk`。首次运行会自动生成 `android/trainingday.jks`（口令 `trainingday`）用于签名，**请自行备份**：换 key 后无法覆盖安装。

壳的实现：WebView 通过拦截 `https://app.local/` 从 assets 读页面，origin 是 https，所以 `localStorage` 能正常持久化（`file://` 下会被限制）。没有网络权限，外部链接一律拦截。

## 测试

解析器和动作库逻辑从 `index.html` 里按标记块抽取后直接执行，保证测的就是最终发出去的那份代码。

```bash
node --test
```

24 个用例覆盖：计划解析、Markdown 符号清理、按部位补动作、小模型校正钩子。

## 结构

```text
index.html          整个 App（HTML + CSS + JS 内联，唯一数据源）
android/            安卓原生壳
  AndroidManifest.xml
  src/…/MainActivity.java
  res/               图标、主题、字符串
  build.ps1          无 Gradle 打包脚本
test/
  planParser.test.js    粘贴计划 → 周计划解析
  markdownPlan.test.js  Markdown 符号、纯符号假动作清理
  exLib.test.js         按部位自动补动作清单
  semFix.test.js        本地小模型校正（仅原生壳内生效）
```

## 说明

- 皮肤是对通用设计语言（材质纸面、磨砂玻璃）的实现，**与任何品牌官方无关**，不含第三方商标、Logo 或受保护图案。
- 训练计划仅为个人记录工具，不构成训练或医疗建议。

## License

[PolyForm Noncommercial License 1.0.0](./LICENSE) —— **源码可见，非开源（source-available）**。

可以自用、学习、修改、免费分享；**不可以出售本软件或任何副本，不可以把软件副本变成经济收益**（付费下载、捆绑销售、商业产品内置、公司经营活动内使用都不行）。需要商用请单独联系作者授权。

通俗版条款见 [LICENSE.zh.md](./LICENSE.zh.md)。

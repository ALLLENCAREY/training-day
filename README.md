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
- **粘贴导入**：把教练发的文字计划整段粘进去，自动拆成「周几练什么、每个动作几组几次」，支持 Markdown 符号、时长、部位补全。默认**只更新这次写到的日子**，其余保持原样，想整周重做就勾「整周替换」；没认出来的行也会原样留成动作，不会悄悄吞掉。
- **AI 动作名纠正（可选）**：规则认不准的动作名（「哑铃卧推上斜」「绳索下压三头」），一次导入整批发给大模型，让它从 26 条动作库里挑最接近的一条，拿不回来就不改。默认走智谱免费模型 `glm-4-flash-250414`（**不花钱**），Key 在设置页填；不填、断网、超时（20 秒）都静默回落纯规则，随时可关。包里不再带本地模型，安装包因此从 32 MB 降到 8 MB 左右。
- **今日视图**：只显示今天的计划，动作逐条勾选，进度环实时反馈，意外点击也不会丢数据。
- **本周 / 记录**：按周查看安排，历史打卡留痕；记录页顶部有日期条，点开月历选任意一天，直接跳到那天补打卡。
- **自动休息计时**：送组间休息倒计时，切后台也能校准回来。
- **两套皮肤**：Material（`Google`，纸面 + 柔光）与 Frosted（`APPLE`，磨砂玻璃 + 大圆角），一键切换。
- **跟随系统深浅色**：外观选「跟随系统」时，手机切深色/浅色会实时跟着变（改完切回页面也会重新对齐）。
- **本地优先**：`localStorage` 持久化，刷新不丢；没有任何请求发出去。

## 使用

### 装 APK（安卓手机）

到 [Releases](../../releases) 下载 `training-day-x.y.z.apk`，传到手机安装即可（首次需允许「安装未知来源应用」）。

国内直连 GitHub 慢的话，三个办法任选：

- 走代理下同一个文件：`https://gh-proxy.com/` 或 `https://ghfile.geekertao.top/` 拼在完整下载地址前面。
- 用 App 自己的「检查更新」：它已经把上面几个源都排进去了，逐个试，谁通用谁，还带断点续传，网断一次不用重下。
- 在 [Gitee 镜像](https://gitee.com/ReDiveCarey/training-day) 看源码（全部代码都在，可直接照着 `android/build.ps1` 自己打一个包）。

包名 `xyz.huangzhihui.trainingday`，minSdk 24（Android 7.0 起），targetSdk 34，约 **8 MB**（1.4.3 起把本地 ONNX 模型和运行时整块删掉了），申请通知、开机自启、网络、安装未知应用四项权限。**网络只有两个用处**：「检查更新」和你主动开启的 AI 动作名纠正（只发动作名字符串，不传计划内容、不传打卡记录，也可在设置里关掉）。

### AI 纠正怎么配

设置 → 「AI 纠正动作名」：

- 开关：关掉就完全只用规则，一个字节都不往外发。
- Key：去 [open.bigmodel.cn](https://open.bigmodel.cn) 注册拿一个，粘进来即可。免费模型 `glm-4-flash-250414` 单次导入只消耗几百 token，免费额度够用很久。
- 模型：默认 `glm-4-flash-250414`；想更准可以填 `glm-4.5-flash`（也免费，但排队时可能要等 30 秒以上，超时会自动跳过）。

自己打包时想预置 Key：`pwsh -File android/build.ps1 -AiKey "你的key"`，Key 只写进这次构建的 `assets` 副本，仓库里的 `index.html` 始终是空 Key。

### 网页版

```text
直接用浏览器打开 index.html
```

想挂到网上：

1. 仓库 Settings → Pages → Source 选 `main` 分支根目录。
2. 打开 `https://<你的用户名>.github.io/<仓库名>/`。

手机使用建议把页面「添加到主屏幕」，配合 Safari / Chrome 全屏运行，观感接近原生。

### 内置更新

设置页底部有「检查更新」，装过 1.3.1 之后就能在应用里直接升版本：

1. 点「检查更新」→ 读 `latest.json`，比较 `versionCode`，有新版本就列出说明和体积。
2. 点「下载并安装」→ **先试差分补丁**（只有一百多 KB），不行再走整包；整包也依次试清单里 `mirrors` 的地址（Gitee 与代理镜像优先，海外直连 GitHub 也留着）。
3. 补丁会拿本机已安装的 APK 当旧包，在手机上就地合成新包，全程流式、峰值内存几十 KB。
4. 下载完做三道校验：**体积、SHA-256、应用签名**。三项必须全对，否则丢弃重来，绝不安装。
5. 校验通过后拉起系统安装器覆盖安装，数据（记录、计划、皮肤）都保留。

**后台下载**：下载和补丁合成都在前台服务（`UpdateService`）里跑，点完就能退出应用，锁屏也不中断；进度挂在通知栏（百分比 + 实时速度），通知栏点「取消」立刻停。网络断了或某个源给的是旧包，已下载的部分会留在 `.part` 文件里，下一个源用 `Range` 从断点接着下，不用从头再来——这一点对国内直连 GitHub 特别有用，32 MB 断一次不至于白下。下完点通知回到应用就能装。

> 需要 `FOREGROUND_SERVICE` 与 `FOREGROUND_SERVICE_DATA_SYNC` 两个权限，Android 14 起前台服务必须声明类型，这里用 `dataSync`。

补丁引擎没变，只是包本身小了：1.4.3 起整包只有 8 MB 左右，补丁通常是几十 KB，合成耗时约 0.2 秒，结果与官方包逐字节一致。

补丁格式见 `docs/` 说明，实现是 `PatchGen`（PC 端生成）＋ `PatchApplier`（手机端合成，纯 Java 无 Android 依赖，可以在 PC 上用 javac 直接验证）。清单里 `patches[]` 每项形如：

```json
{ "from": 5, "to": 6, "asset": "patch-5-6.bin", "size": 120536, "sha256": "…", "mirrors": ["…"] }
```

`from` 与本机 `versionCode` 不一致就不用补丁；跨两个版本以上也直接走整包，不做链式补丁，宁可多下几十 MB 也不赌合成结果。

清单地址按 `Gitee → jsDelivr → GitHub raw → 代理` 顺序试，下载地址在 `latest.json` 的 `mirrors` 数组里，换源只改清单、不用重发版。**每个源下载完都会立刻校验**，某个源返回的是旧包（内容不符）会自动换下一个，不会拿旧包报「校验失败」卡住。想自己发版看 `android/build.ps1` 与仓库根的 `latest.json`。

## 自己打 APK

安卓壳在 `android/`，**不用 Gradle**，一条命令出包：

```powershell
# 需要 JDK 17 + Android SDK（build-tools;34.0.0、platforms;android-34）
$env:ANDROID_SDK = "C:\Android\sdk"
$env:JAVA_HOME   = "C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot"
pwsh -File android/build.ps1
```

产物在 `dist/training-day-1.4.0.apk`。首次运行会自动生成 `android/trainingday.jks`（口令 `trainingday`）用于签名，**请自行备份**：换 key 后无法覆盖安装。

1.4.3 起包内没有原生库，`build.ps1` 只做四件事：`aapt2 compile/link` 出资源与 `R.java`、`javac` 编 Java、`d8` 出 `classes.dex`、`zipalign` + `apksigner` 签名。

壳的实现：WebView 通过拦截 `https://app.local/` 从 assets 读页面，origin 是 https，所以 `localStorage` 能正常持久化（`file://` 下会被限制）。外部链接一律拦截，页面跳转不出壳；网络能力只给内置更新用（`Updater.java` 里那几个固定域名）。

## 测试

解析器和动作库逻辑从 `index.html` 里按标记块抽取后直接执行，保证测的就是最终发出去的那份代码。

```bash
node --test
```

29 个用例覆盖：计划解析、Markdown 符号清理、按部位补动作、AI 纠正（白名单校验、代码围栏剥离、id 原样回传、超时回落、重复回灌只处理一次）。

## 结构

```text
index.html          整个 App（HTML + CSS + JS 内联，唯一数据源）
android/            安卓原生壳
  AndroidManifest.xml
  src/…/MainActivity.java       WebView 壳 + TrainApp 桥（存储/提醒/AI 调用）
  src/…/AiHttp.java             智谱 OpenAI 兼容接口的一次性调用（429/5xx 重试一次）
  src/…/AlarmReceiver.java      到点通知
  src/…/BootReceiver.java       开机重排闹钟
  src/…/Updater.java            内置更新：查清单 / 多源下载 / 三重校验 / 调起安装器
  src/…/UpdateCore.java         更新用的纯逻辑（版本比较、哈希、体积格式化）
  src/…/PatchInfo.java          清单 patches[] 解析与补丁地址选择
  src/…/PatchApplier.java       差分补丁合成（纯 Java，无 Android 依赖，可 PC 端验证）
  src/…/UpdateConfig.java       清单地址与仓库配置
  src/…/ApkProvider.java        把缓存里的安装包授给系统安装器（替代 FileProvider）
  assets/index.html             构建时从根目录同步的页面副本（不进版本库）
  res/               图标、主题、字符串
  build.ps1          无 Gradle 打包脚本
test/
  planParser.test.js    粘贴计划 → 周计划解析
  markdownPlan.test.js  Markdown 符号、纯符号假动作清理
  exLib.test.js         按部位自动补动作清单
  aiFix.test.js         AI 动作名纠正（仅原生壳内生效，网页版自动跳过）
```

## 第三方服务

- AI 纠正用的是**智谱开放平台**的 OpenAI 兼容接口（`https://open.bigmodel.cn/api/paas/v4/chat/completions`），默认模型 `glm-4-flash-250414`，免费。
- 1.4.3 起不再打包 ONNX Runtime 与 `bge-small-zh-v1.5`，仓库里也没有模型文件了；补丁更新依赖的只是「新旧包字节差异」，与模型无关。

## 更新记录

**1.4.1**

- 后台下载：下载与补丁合成放进前台服务，退出应用、锁屏都继续，进度在通知栏（带速度、可取消）。
- 断点续传：网络中断或换源时保留 `.part`，下一个源 `Range` 接着下，不再从头重来。
- 1.3.1 与 1.4.0 升级补丁分别 122 KB / 96 KB，都能一次性直接升到 1.4.1。

**1.4.0**

- 更新改成差分补丁：模型和引擎字节没变，升级包从 32 MB 降到 **120 KB**，手机上合成约 0.2 秒，结果与官方包逐字节一致；跨两版以上仍走整包。
- 手动填写计划：设置 → 计划 → 手动填写，周一到周日逐天改名和动作，页内返回键直接回到设置。
- 外观跟随系统：读原生 `Configuration.uiMode`，系统切深色立刻跟着变（不再依赖 WebView 的 `prefers-color-scheme`）；状态栏与导航栏按页面实际底色着色。
- 下载更稳：每个源下完立刻校验，某个源给旧包会自动换下一个，不再直接报「校验没通过」。

**1.3.1**

- 清单加 Gitee 主源（国内直连最快），安装包也挂一份 Gitee Release；GitHub / jsDelivr / 代理仍在备选。

**1.3.0**

- 内置更新：设置页多了「检查更新」，应用内下载新包 → 体积 / SHA-256 / 签名三重校验 → 调起系统安装器覆盖安装，数据全保留。
- 清单与安装包都走多源：jsDelivr / GitHub raw / 代理，国内不翻墙也能升。
- 新增网络与「安装未知应用」权限，仅为更新服务；页面本身仍不发请求。

**1.2.0**

- 记录页新增日期条与月历，选一天直接跳过去打勾。
- 粘贴导入改成增量合并：只改这次写到的日子，可勾「整周替换」；明确写了「休息」的日子会从计划里摘掉。
- 解析器增强：「2×每侧8-10」这类每侧写法、「2×20-30秒」这类计时动作、「有氧30分钟」这类只有时长的条目都能认；认不出的行不再丢弃。
- 设置页去掉所有说明性注释，卡片标题放大；修掉底部导航挡住最后一张卡片的问题。

## 说明

- 皮肤是对通用设计语言（材质纸面、磨砂玻璃）的实现，**与任何品牌官方无关**，不含第三方商标、Logo 或受保护图案。
- 训练计划仅为个人记录工具，不构成训练或医疗建议。

## License

[PolyForm Noncommercial License 1.0.0](./LICENSE) —— **源码可见，非开源（source-available）**。

可以自用、学习、修改、免费分享；**不可以出售本软件或任何副本，不可以把软件副本变成经济收益**（付费下载、捆绑销售、商业产品内置、公司经营活动内使用都不行）。需要商用请单独联系作者授权。

通俗版条款见 [LICENSE.zh.md](./LICENSE.zh.md)。

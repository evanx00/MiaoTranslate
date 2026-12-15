# 译阅喵（MiaoTranslate）v1.3.0

> 安卓屏幕悬浮漫画翻译：在漫画网页或漫画 App 里点一下悬浮球，把当前这一屏的漫画文字翻成中文，直接把译文盖在原文位置上；**长按悬浮球还能自动向下滚动、整段采集并一次翻译**；手机长截屏/长图也能整张翻译。

> **GitHub 仓库**：<https://github.com/evanx00/MiaoTranslate>
> **下载安装包**：见仓库的 [Releases](https://github.com/evanx00/MiaoTranslate/releases)（v1.3.0 附带 APK、安装与使用说明、SHA-256 校验值）。
> **安全说明**：发布签名 keystore、`keystore.properties`、本地 SDK 工具链（`.tooling/`）、旧版 APK 与构建缓存均**不包含在本仓库中**；仓库内只保留源码、图标资源和文档。自行构建 release 时请配置你自己的签名。

**当前状态**：**v1.3.0** 已写完并构建出签名 APK（2026-12-15）。
- v1.0.0 已由主人在 iQOO Neo 10 真机试用确认「非常棒」；
- v1.1.0（长图分块、精细识别+补译、按钮自动隐藏、悬浮球变淡、开发者/反倒卖声明）、v1.2.0（长按自动滚屏采集、文案改名）与 v1.3.0（长图拼接崩溃修复、改名译阅喵/MiaoTranslate、新图标）的**新增功能尚未在真机上实测**（构建机没有手机、没有真实 DeepSeek Key），请按 [`docs/测试与验收.md`](docs/测试与验收.md) 验收。
- 名字来历：v1.3.0 按要求把软件名从「漫译（MangaTrans）」改为「**译阅喵（MiaoTranslate）**」，应用包名 `com.xiaoqiu.mangatranslator` 与签名保持不变，可直接覆盖安装旧版，设置与 API Key 不丢。

> ⚠️ **给主人的卸载提醒**：为构建 App，在 `D:\workspace\manga-translator\.tooling` 装了一套 JDK 17 + Android SDK + Gradle（约 2.9 GB，未改系统环境变量）。用完、确认不再重新打包后，运行 `scripts\cleanup-toolchain.cmd` 即可一键卸载，详见 [`docs/环境改造与卸载.md`](docs/环境改造与卸载.md)。

**开发者**：雪澌　·　**AI 协作**：小依（AI）　·　**联系邮箱**：3091752783q@gmail.com

> **反倒卖声明**：本应用由雪澌与小依（AI）用心制作，**免费分享给诸位同志使用**。请勿倒卖、付费转售或二次打包牟利；如果你是通过付费购买得到的，说明你被骗了，请发邮件联系作者。

---

## 一、v1.3.0 更新内容

### 1. 修复长截屏/自动滚屏翻译报「Canvas: trying to use a recycled bitmap」

**现象**：长按悬浮球自动滚屏采集、或翻译长截屏时，偶尔弹出/提示：

> 出了点小问题：Canvas: trying to use a recycled bitmap android.graphics.Bitmap@…

**根因**（`capture/ScrollCapture.kt`）：
- 自动滚屏拼接首屏时，如果页面**没有固定栏要裁**（`topCrop == 0 && bottomCrop == 0`，例如很多全屏条漫页/长图查看器），`Bitmap.createBitmap` 会直接返回首屏 `Bitmap` 本身，而不是新副本；
- 这块首屏被直接放进「待拼接的 `strips` 列表」，紧接着循环又把 `prevBmp` 当作「用完的上一屏」`recycle()` 掉了；
- 等采集结束、`Canvas(out).drawBitmap(strip, …)` 真正往长图上画时，第一块拼图已经是回收状态，于是抛出 `Canvas: trying to use a recycled bitmap`。
- 第二次检查还发现一个潜在同类问题：若首屏已经是 `strips` 成员后因「达到高度上限」提前结束、进入「退回单屏」分支，原代码会把 `strips` 全部回收，可能把随后要返回给 OCR 的当前屏也回收掉。

**修复**：
- 记录首屏裁剪结果是否和上一屏是同一个对象；是的话所有权交给 `strips`，循环不再回收该 `Bitmap`；
- 「一屏都没拼成」的退回分支回收 `strips` 时跳过 `lastScreen`，需要留给调用方的当前屏不会再被误回收；
- 新增回归单元测试 `fullHeightBaseStripKeepsPreviousOwnedByStrips`，锁住这条所有权规则；单元测试由 17 个增至 **18 个**。

### 2. 改名：译阅喵（MiaoTranslate）

- 应用名称：**译阅喵**；英文名：**MiaoTranslate**（首页标题、设置关于、关于弹窗、无障碍服务名称与说明、通知栏、悬浮球辅助说明、安装说明与文档全部同步）。
- 包名 `com.xiaoqiu.mangatranslator`、应用 ID、签名证书、内部存储键名**保持不变**，旧版可直接覆盖安装，设置/API Key 保留；无障碍里的服务名会随新版本显示为「译阅喵」，若覆盖后长按/截屏没反应，把无障碍里的「译阅喵」关一下再开即可。

### 3. 新图标（按主人给的图 2）

- 用图 2（猫耳白紫发少女 + 猫猫 + 书本「文/A」+ 气泡「文→A」）重新生成整套图标：
  - Android 8+ 自适应图标：蓝紫柔和渐变底色 + 居中插画前景（已按 72dp 安全显示区留好边距，圆形/圆角矩形/超椭圆桌面遮罩都不会切到「文」「A」和猫猫）；
  - Android 13+ 主题图标（Monochrome）：单色猫耳对话气泡 + 三个圆点（`drawable/ic_launcher_monochrome.xml`）；
  - 传统 PNG 图标：`mipmap-mdpi`～`mipmap-xxxhdpi` 的方形与圆形两套兜底；
  - 应用内：首页顶部新增圆形品牌小图标 + 「译阅喵 / MiaoTranslate」标题。
- 图标源文件与生成脚本仅保留在构建机本地（`.tooling/icon-work/`，不随仓库上传）；App 所需的各密度图标资源已全部提交在 `app/src/main/res/`。

### 4. 其他

- 版本升到 **1.3.0**（versionCode 4），与 v1.0.0～v1.2.0 同签名，直接覆盖安装即可。
- v1.2.0 的长按自动滚屏采集、v1.1.0 的补译/长图分块/按钮自动隐藏/悬浮球变淡等能力全部保留。

> v1.1.0 / v1.2.0 的功能说明见下文与历史文档。

## 二、交付物

| 文件 | 说明 |
|---|---|
| `dist\MiaoTranslate-v1.3.0.apk` | **当前版本**：v1.3.0 签名 release APK（67,819,636 字节，约 64.7 MB，Android 11 及以上） |
| `dist\MiaoTranslate-v1.3.0.apk.sha256` | 当前 APK 校验值（SHA-256：`14007CB707D8D98EDF9B368144FBA8C7C9B7D93FB023826BA5BDA4578CC0A908`） |
| `dist\安装与使用说明.txt` | 发给朋友/自己看的安装与使用说明（v1.3.0，含长按滚屏与本次修复） |
| `dist\mangatrans-v1.2.0.apk`、`v1.1.0`、`v1.0.0` | 旧版备份，可回退（非必需） |
| `docs\测试与验收.md` | 构建机已验证项 + 真机验收清单 + 反馈模板 |
| `docs\环境改造与卸载.md` | 工具链安装记录、卸载步骤、签名信息 |
| `docs\方案设计.md` | 方案设计文档（含 v1.0～v1.3 实施状态） |
| `keystore\mangatrans-release.jks`、`keystore.properties` | 发布签名（同一套签名，覆盖安装不丢设置/Key） |
| `scripts\` | 工具链安装/构建/卸载脚本 |
| `app\` 等 | 完整 Kotlin 工程源码 |

## 三、装了之后怎么用（手机端）

1. **安装/升级**：把 `dist\MiaoTranslate-v1.3.0.apk` 传到手机，点开安装（已装旧版可直接覆盖，设置和 Key 保留）。
2. **权限引导**：首次打开按引导开启悬浮窗、无障碍截屏、通知；vivo 建议做后台保活（后台高耗电、自启动、最近任务锁定）。**从旧版升级后若长按滚屏或截屏不工作，把无障碍里的「译阅喵」关一下再开**。
3. **填 API Key**：设置 → DeepSeek 翻译 → 填自己的 Key（<https://platform.deepseek.com> 申请）→ 保存 → 可「测试连接」。
4. **点一下悬浮球 = 翻译当前屏**：浏览器/漫画 App 里点球 → 等识别/翻译 → 结果页。
5. **长按悬浮球 = 自动向下滚屏翻译长图**：在条漫/长图页面长按球约半秒 → 自动滚动采集 → 整张翻译 → 结果页上下滑动看。（不用先保存长图；采集时原页面会滚到采集底部。）
6. **长截屏也能整张翻**：系统长截屏/保存长图 → 首页「相册/长图翻译」或分享给「译阅喵」→ 分段识别、整张翻译。
7. **结果页操作**：
   - 顶部按钮（返回 / 补译 / 看原文）4 秒后自动隐藏；点空白处显示/隐藏；点译文块看「原文 + 译文」；返回键随时退出。
   - 长图上下拖动浏览；双指缩放（1–4.5x）；放大后可拖动。
   - **补译**：点右上角「补译」→ 框住漏译/没认出的字 → 松手自动放大重认 + 翻译，补到原位置。
   - **看原文 / 看译文**：切换原图与译文；补译后的块也在译文层。
8. **停止悬浮球**：通知栏「停止悬浮球」或首页「停止悬浮球」。

### 遇到防截屏怎么办

部分正版漫画 App 开了系统级防截屏（`FLAG_SECURE`），截出来是黑屏——系统限制，任何截屏/录屏都救不了。App 会提示「这个页面可能禁止截屏」。可改用：**浏览器网页版** / **相册/长图翻译** / **分享图片给译阅喵**。（长按滚屏也需要能截屏；防截屏页面第一屏就会失败并提示。）

### 出问题怎么反馈

设置 → 缓存与隐私 → **复制最近诊断日志**，粘贴发给小依，再附上：手机型号、Android/OriginOS 版本、在哪个 App/网页、哪一步出问题、截图（如果方便）。日志不包含 API Key 和截图。

## 四、已实现的功能（v1.3.0）

- **入口**：悬浮球（点一下=当前屏；长按=自动滚屏采集长图）、相册/长图选图（Photo Picker，无需存储权限）、系统分享图片给「译阅喵」。
- **自动滚屏采集**：无障碍手势慢速上滑（0.44 屏/次，650ms）→ 等页面停稳 → 截屏 → 用 24 列亮度行采样做固定头尾检测（状态栏/标题栏/底栏自动裁掉）与滚动位移重叠匹配（步长 1px）→ 拼接新内容；最多 10 屏 / 14000px；失败/到页底/无滚动自动停；一屏没拼成则退回单屏翻译；采集时隐藏悬浮窗并通过通知栏显示进度。**v1.3.0 修复无固定栏时首屏被提前回收导致拼接失败的问题。**
- **截屏**：无障碍 `takeScreenshot`；截屏前自动隐藏球与提示；节流；黑屏检测；错误分类提示。
- **OCR**：ML Kit 文本识别 v2 本地离线（日语 + 英语）；长图按 2000px 分段（重叠 260px）原生分辨率识别 + 精细放大 1.3~1.4x + 完整块优先去重；按阅读顺序编号；过滤纯符号/数字块；识别进度（x/y）。
- **翻译**：DeepSeek（OpenAI 兼容）；整屏/整张一次发；JSON 输出；60 块 / 5000 字自动分批，显示「正在翻译 x/y…」；`response_format=json_object`（400 自动降级）；解析容错（围栏/数组/map 兜底）；超时/网络/401/402/429/5xx 中文提示；失败自动重试 1 次；只发文字、不发截图。
- **结果页**：冻结图 + 译文覆盖（底衬自动取色/白底/黑底、字号自适应、对比色、窄高框竖排、超长省略）；长图按宽适配 + 上下滚动；双指缩放、拖动；点块看原文；原文/译文切换；翻译失败保留原图可重试；缺 Key 可跳设置；无文字可补译；**框选补译**（放大 2.2x → 失败再 2.8x + 灰度 + 对比度增强 → 翻译追加，保持滚动位置）；**按钮 4 秒自动隐藏、点空白切换**；全屏沉浸 + 常亮；超高图软件绘制；退出释放 Bitmap。
- **悬浮球**：猫耳「译」字；单击/长按/拖动贴边；处理转圈；闲置 3.5 秒变 35% 半透明、点一下恢复；截图/看结果时自动隐藏、返回后恢复；前台服务 + 通知（含「停止悬浮球」与反倒卖文案）；START_STICKY；采集起止震动反馈（VIBRATE）。
- **设置**：API Key（Keystore AES-GCM）、Base URL、模型、源语言（日语/英语）、覆盖样式、精细识别、结果页按钮自动隐藏、悬浮球自动变淡、清缓存、复制诊断日志、关于/开发者信息/复制邮箱/反倒卖声明。
- **开发者与声明**：首启弹窗、设置关于、首页底部、通知文案；开发者 雪澌、AI 协作 小依（AI）、邮箱 3091752783q@gmail.com；文案「免费分享给诸位同志使用」。
- **图标与品牌**：译阅喵 / MiaoTranslate；新自适应图标 + 主题单色图标 + 传统 PNG + 首页品牌小图标。
- **诊断**：本地 `files/logs/app.log`（约 100KB 上限，不记录 Key/截图/完整译文），设置页可复制。
- **分发**：release 签名（v2），覆盖安装兼容 v1.0.0/v1.1.0/v1.2.0；Android 11+。

## 五、已知限制（后续可继续做）

- **长按自动滚屏的适用面**：只对「竖向可滚动」的页面有效（条漫网页/阅读器/长图查看器/信息流）；分页阅读、横向翻页、JS 接管滚动的页面可能滚不动或匹配失败，会自动退回单屏翻译。固定头尾靠图像检测自动裁切；如果页面有动态横幅/广告/悬浮按钮或懒加载太慢，可能在某一屏停住（已采集的仍会用）。最长 10 屏 / 约 14000px；采集结束后原页面停在采集到的底部，不会自动滚回原位。若想要更完整的整话长图，系统长截屏/相册方式更稳。
- **v1.3.0 修复尚未真机验证**：构建机没有手机，根因是代码级定位并通过单元测试约束所有权规则；请主人在之前会报错的同一长图页面再长按试一次。
- **极端艺术字/草书/手写拟声词**：本地 ML Kit 能力有限；「补译」能救一部分小字/浅色字，不保证所有草书都能认；若这类字很多，下一步可评估漫画专用 OCR 或可选云端 OCR（需要额外 Key）。
- **长图入口**：相册/分享的长图最高约 14000px（超过等比缩到 14000）；长图 OCR 约 1–2 秒/段 + 翻译分批，10 段左右可能要 20–40 秒，进度会显示。
- **底衬遮盖**：仍用不透明底衬盖原文，未做 inpainting 擦除重绘；气泡背景复杂时可能像贴补丁。
- **OCR 竖排**：按 ML Kit block 为翻译单元，复杂气泡可能拆行；窄高框译文会自动竖排，但整页气泡级排版/描边字体未做。
- **未做**：MediaProjection 录屏兜底、气泡检测、术语表 UI、历史记录、结果图保存/分享、裁剪翻译区域、离线翻译、韩语 OCR、手动改译文。
- **包体**：约 64.7 MB（ML Kit 多 ABI 原生库 + 离线模型）；release 未开混淆，优先稳定。

## 六、工程结构与构建

```
manga-translator/
├─ dist/                         ← APK（v1.3.0 / v1.2.0 / v1.1.0 / v1.0.0）与安装说明
├─ docs/                         ← 方案、环境与卸载、测试验收
├─ keystore/ + keystore.properties ← 发布签名（勿丢、勿公开）
├─ scripts/
│  ├─ setup-toolchain.ps1/.cmd   ← 在 .tooling 安装 JDK17+SDK+Gradle（可重复运行）
│  ├─ build.ps1/.cmd             ← 构建 debug / -Release / -Test
│  └─ cleanup-toolchain.ps1/.cmd ← 卸载 .tooling 工具链
├─ app/src/main/java/com/xiaoqiu/mangatranslator/
│  ├─ capture/   无障碍截屏服务（含手势滑动）+ ScreenCapturer + ScrollCapture（自动滚屏采集）+ ScrollMatcher（拼接匹配算法）
│  ├─ ocr/       OcrEngine 接口 + ML Kit 实现（长图分块/放大/去重/进度）
│  ├─ translate/ Translator 接口 + DeepSeek 客户端 + 提示词 + JSON 解析（分批/进度）
│  ├─ pipeline/  PipelineCoordinator（存图→OCR→翻译→落盘；重试；框选补译）
│  ├─ render/    OverlayLayoutEngine（底衬/字号/横竖排计算）
│  ├─ overlay/   FloatingBallService + FloatingBallView（单击/长按/变淡/贴边）+ 状态
│  ├─ data/      Models/RunStore/SettingsStore(KeyVault 加密)
│  ├─ ui/        MainActivity(Home/Onboarding/Settings) + ResultViewerActivity + ResultOverlayView + AboutInfo
│  └─ util/      ImageUtils（长图加载/增强）、Errors、AppLog
├─ app/src/test/ 18 个 JVM 单元测试（翻译解析/分块/提示词 + 滚屏拼接算法与回收所有权）
├─ app/src/main/res/ 自适应/传统图标、单色主题图标、首页品牌图、字符串等
└─ .tooling/     本机工具链与图标生成源文件（可一键卸载，不要提交到版本库）
```

### 构建命令（本机）

```powershell
# 构建 debug APK（含单元测试）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build.ps1 -Test
# 构建签名 release APK（含单元测试）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build.ps1 -Test -Release
# 或双击 scripts\build.cmd
```

- 产物：`app\build\outputs\apk\debug\app-debug.apk`、`app\build\outputs\apk\release\app-release.apk`。
- 本机系统 Temp 目录对 Java/Kotlin 不可写，`build.ps1` 已把 `TMP/TEMP/java.io.tmpdir` 指到 `.tooling\tmp`。
- 本机 Gradle wrapper 在线下载发行包会卡住，所以 `build.ps1` 直接用 `.tooling\gradle-8.9\bin\gradle.bat`。
- 版本锁定：AGP 8.7.3 / Kotlin 2.0.21 / Compose BOM 2024.12.01 / ML Kit 16.0.1 / OkHttp 4.12.0 / kotlinx-serialization 1.7.3；compileSdk 35、targetSdk 35、minSdk 30；versionCode 4、versionName 1.3.0。

## 七、签名与重新发布

- keystore：`keystore\mangatrans-release.jks`（PKCS12，alias `mangatrans`，密码见 `keystore.properties` 和 `docs\环境改造与卸载.md`）。
- v1.3.0 与 v1.0.0/v1.1.0/v1.2.0 使用同一套签名（证书 SHA-256 `7dcc3d1846eacd8e7c4c86cd5aa0293538689312386bfb8a2509c7ec2d068021`），可直接覆盖安装，设置与 API Key 保留。
- 朋友安装新版本也直接覆盖即可；若换签名则需卸载重装。

## 八、隐私与版权

- 截图/长图只在本机缓存与处理，不上传；只有 OCR 识别出的**文字**会发送给 DeepSeek（地址/模型可在设置改）。
- 不内置漫画源、不做批量导出传播；翻译结果仅供个人阅读学习，请支持正版漫画。
- 不集成统计/广告 SDK，无账号体系。
- 开发者：雪澌；AI 协作：小依（AI）；联系：3091752783q@gmail.com。免费分享给诸位同志使用，请勿倒卖。

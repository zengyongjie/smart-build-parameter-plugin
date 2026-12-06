# Smart Build Parameter Plugin 测试验证文档

- **版本**: v1.1（全场景复验，对应 [需求文档](./REQUIREMENTS.md) v1.1 / 插件 0.1.1；v1.0 对应插件 0.1.0）
- **日期**: 2026-12-06（初稿 2026-11-03）
- **核心原则**: ① 新功能稳定可用；② **不得破坏 Jenkins 原有框架与功能**（回归红线，见 §7）；③ **不泄漏资源**（进程、线程、描述符、连接、堆，见 §4.9 / NFR-6）。

---

## 1. 目的与范围

验证 REQUIREMENTS.md 中 FR-1 ~ FR-6 与 NFR-1 ~ NFR-6 的正确实现，以及插件与 Jenkins 核心及既有功能的兼容性。覆盖五层测试：**单元/集成（自动化）→ UI 结构（自动化）→ 真实 Jenkins 端到端（脚本化）→ 真实浏览器（DevTools 协议驱动）→ 回归（自动化 + 真实实例）**。

## 2. 测试环境

| 环境 | 用途 | 说明 |
|---|---|---|
| EN-A 自动化测试 | 单元 / JenkinsRule 集成 / UI 结构断言 / 安全 / 性能 / 声明式 Pipeline / 国际化 / 资源安全 | Docker `maven:3.9-eclipse-temurin-21` 内 `mvn verify`（复用 `~/.m2` 缓存）；JenkinsRule 每类启动内存 Jenkins；GitHub CI 在 JDK 17 / 21 双矩阵上重跑 |
| EN-B 本机真实 Jenkins | 端到端 / 回归冒烟 / 截图 | 用户已部署：`http://localhost:8080`（WSL Docker，admin）。API Token 等敏感信息**不写入仓库文档**，从仓库未跟踪文件 `.local/jenkins.env` 读取（`JENKINS_URL` / `JENKINS_USER` / `JENKINS_TOKEN`） |
| EN-C 一次性真实 Jenkins | 安装 / 禁用 / 启用 / 卸载 / 重装回归、声明式 E2E、在线性能 | 与 EN-B 同镜像（`jenkins/jenkins:2.580.2-lts`）的临时容器 `sbp-reg`（`http://127.0.0.1:8090`，匿名管理员、跳过 Setup 向导），挂独立 JENKINS_HOME，只装入本插件硬依赖闭包 + `workflow-aggregator`；第三方系统由宿主机桩模拟。用完即弃，不触碰 EN-B。驱动脚本与 Job 定义在 `.local/e2e/`（未入库） |
| EN-D 一次性真实 Jenkins + 真实浏览器 | 全场景复验：全周期回归、参数矩阵、在线资源探针、真实浏览器交互 | 同 EN-C 的做法重建容器（`setup.sh`），在**真实控制器 JVM** 上用 `jcmd` 取线程转储与 GC 后堆、读 `/proc` 取描述符与进程；浏览器为 Windows 侧无头 Chrome（独立 profile），由 Node 经 DevTools 协议驱动（`browser.mjs`），跟随系统语言（中文），因此同时覆盖了中文界面 |

## 3. 测试策略与用例矩阵

用例编号规则：`TC-<需求号>-<序号>`；级别：`UT`(单元) `IT`(JenkinsRule 集成) `UI`(DOM/结构断言) `E2E`(真实 Jenkins) `BR`(真实浏览器) `REG`(回归) `SEC`(安全) `PERF`(性能) `RES`(资源安全)。

| 需求 | 自动化用例（EN-A） | E2E/真实实例用例 |
|---|---|---|
| FR-1 | TC-FR1-001~008 | TC-FR1-E01~E02、TC-BR-001 / 005 |
| FR-2 | TC-FR2-001~007 | TC-FR2-E01 |
| FR-3 | TC-FR3-001~008 | TC-FR3-E01~E03、TC-BR-002 / 006 / 007 |
| FR-4 | TC-FR4-001~007 | TC-FR4-E01~E02、TC-BR-003 |
| FR-5 | TC-FR5-001~003 | TC-FR5-E01~E03、TC-BR-004 / 009 |
| FR-6 | TC-FR6-001~004 | TC-FR6-E01~E02、TC-BR-010 |
| 声明式 Pipeline | TC-DECL-001 | TC-DECL-E01 |
| 国际化（NFR-5） | TC-NFR5-001 | EN-D 真实浏览器（中文系统） |
| 回归红线 | TC-REG-001~006（映射见 §7） | TC-REG-E01~E04（EN-C / EN-D 全周期） |
| 安全 / 性能 | TC-SEC-002~003、TC-PERF-001~003（见 §6） | TC-SEC-001 回归、TC-SEC-002 在真实浏览器（TC-BR-008）、TC-PERF-001/003 在线测量 |
| 资源与并发安全（NFR-6） | TC-RES-001~012（见 §4.9） | TC-RES-E01~E02（在线探针） |

自动化用例与测试类的对应关系：

| 测试类 | 覆盖 |
|---|---|
| `SmartBooleanParameterDefinitionTest` | TC-FR1-001~008 |
| `SmartCheckboxParameterDefinitionTest` | TC-FR2-001~007 |
| `SmartSelectParameterDefinitionTest` | TC-FR3-001~008 |
| `HttpSelectSourceTest` | TC-FR4-001~007 |
| `SmartBuildParameterPageDecoratorTest` | TC-FR5-001~003、TC-REG-001 |
| `SmartParameterValueTest` | TC-FR6-001~004、TC-REG-005 |
| `DeclarativePipelineTest` | TC-DECL-001 |
| `LocalizationTest` | TC-NFR5-001 |
| `SecurityTest` | TC-SEC-002、TC-SEC-003、HTTP 响应体编码回归 |
| `PerformanceTest` | TC-PERF-001~003 |
| `ResourceLeakTest` | TC-RES-001~012 |

## 4. 自动化测试用例（EN-A，`mvn verify` 内执行）

### 4.1 FR-1 条件显隐（smartBoolean）

| 用例 | 级别 | 前置 | 步骤 | 预期 |
|---|---|---|---|---|
| TC-FR1-001 | IT | 定义 smartBoolean(controls:'X,Y') + string 参数 X、Y 的 Job | `configRoundtrip(job)` | 配置回读一致（name/defaultValue/controls/description） |
| TC-FR1-002 | UI | 同上，打开 build 页 | 断言参数块存在且带显隐数据属性（`data-controlled-by` 等） | 页面可渲染出显隐控制所需的稳定 DOM 钩子 |
| TC-FR1-003 | UT | 未勾选提交（模拟缺省触发，无该参数值） | 触发构建 | 构建 ParametersAction 中**无** X、Y（决策 D1） |
| TC-FR1-004 | UT | 勾选提交 X、Y 值 | 触发构建 | ParametersAction 含 X、Y 且取值正确 |
| TC-FR1-005 | UT | defaultValue=true | 渲染默认状态钩子 | 默认态为"显示" |
| TC-FR1-006 | IT | controls 含不存在名 'NOPE' | 保存配置 + 渲染 | 保存成功且配置页出现警告；表单忽略缺失项不报错 |
| TC-FR1-007 | IT | Pipeline `properties(parameters([smartBoolean(...)]))`（与声明式 `parameters {}` 同一机制；声明式指令本身见 TC-DECL-001） | 首跑加载 Job 属性，symbol `smartBoolean` 可用 |
| TC-FR1-008 | UI | smartBoolean 未勾选隐藏 minSelected=1 的 smartCheckbox，直接提交表单 | 隐藏参数豁免校验：表单可提交、构建正常，隐藏参数不在 ParametersAction（增补 B） |

### 4.2 FR-2 多选复选框（smartCheckbox）

| 用例 | 级别 | 步骤 | 预期 |
|---|---|---|---|
| TC-FR2-001 | IT | configRoundtrip | options/defaultChecked/delimiter/minSelected 回读一致 |
| TC-FR2-002 | UT | `createValue` 提交 [dev, test] | 值为按序拼接 `dev,test`（delimiter 默认 `,`） |
| TC-FR2-003 | UT | 空选择提交 | 值为空字符串，不抛错 |
| TC-FR2-004 | IT | 自定义 delimiter=`\|` | 拼接使用自定义分隔符 |
| TC-FR2-005 | UI | 渲染表单 | 复选框组渲染、defaultChecked 预勾选；minSelected>0 时提交按钮带校验属性 |
| TC-FR2-006 | IT | options 含分隔符字符（delimiter=","，选项 `a,b`）；或选项重复 | doCheckOptions 返回错误并说明冲突（增补 A） |
| TC-FR2-007 | IT | defaultChecked="nope"（不在 options 中） | doCheckDefaultChecked 返回警告/错误 |

### 4.3 FR-3 Shell 下拉（smartSelect, shell）

| 用例 | 级别 | 步骤 | 预期 |
|---|---|---|---|
| TC-FR3-001 | UT | doFill 请求，command=`printf 'a\n\nb\n'` | 选项恰为 [a, b]（空行过滤、去首尾空白） |
| TC-FR3-002 | UT | command=`exit 1` | 返回结构化错误（非 500），含退出码信息 |
| TC-FR3-003 | UT | command=`sleep 30`，timeout=2s | 2s 超时中止进程，返回超时错误 |
| TC-FR3-004 | UT | 输出 200KB，maxOutput=64KB | 截断并返回超限错误提示 |
| TC-FR3-005 | UT | cacheTtl=60，command=`echo x >> marker; printf ok` | 同 TTL 两次填充只执行一次（marker 行数=1）；TTL 过期后再执行（行数=2）；缓存线程安全（并发填充单次执行） |
| TC-FR3-006 | UT | selectMode=multiple，提交 [b, a] | 值为 `b,a`（保持勾选顺序） |
| TC-FR3-007 | UI | 渲染表单 | 下拉组件含过滤输入与列表容器；单/多选模式 DOM 语义正确（radio/checkbox） |
| TC-FR3-008 | IT | Pipeline `properties(parameters([smartSelect(...)]))`（声明式指令见 TC-DECL-001） | 注册成功并可触发构建取值 |

### 4.4 FR-4 HTTP 下拉（smartSelect, http）

测试内嵌轻量 HTTP 桩（`com.sun.net.httpserver.HttpServer`）作为第三方系统。

| 用例 | 级别 | 步骤 | 预期 |
|---|---|---|---|
| TC-FR4-001 | UT | 桩返回 `["a","b","c"]`（jsonArray） | 选项 [a,b,c] |
| TC-FR4-002 | UT | 桩返回 `{"data":{"list":[{"name":"x"},{"name":"y"}]}}` + jsonPath=`data.list[*].name` | 选项 [x,y] |
| TC-FR4-003 | UT | 桩返回 `a\nb`（textLines） | 选项 [a,b] |
| TC-FR4-004 | SEC | basic 凭证（测试凭证库注入） | 桩断言收到 `Authorization: Basic base64(user:pass)` |
| TC-FR4-005 | SEC | bearer Secret text 凭证 | 桩断言收到 `Authorization: Bearer <secret>`；响应/页面/日志中不出现 secret 明文 |
| TC-FR4-006 | UT | 桩返回 401 / 超时（不响应）/ 非法 JSON | 三种场景均为结构化内联错误，非 500 |
| TC-FR4-007 | IT | Pipeline `properties(parameters([smartSelect(source: httpSource(url:'…'))]))`（声明式指令见 TC-DECL-001） | 注册成功并可构建取值 |

### 4.5 FR-5 / FR-6 呈现层（结构断言；视觉效果走 E2E）

| 用例 | 级别 | 步骤 | 预期 |
|---|---|---|---|
| TC-FR5-001 | UI | 打开 build 页 | 存在 scoped 样式/脚本资源注入标记（本插件命名空间），核心资源未被替换 |
| TC-FR5-002 | IT | 样式开关关闭（系统属性） | 注入行为关闭，DOM 与关闭前差异仅在插件注入部分 |
| TC-FR5-003 | UI | 模拟 JS 资源不可用 | 原生表单控件仍存在且可提交（form action 不依赖插件 JS） |
| TC-FR6-001 | IT | 构建后取 build ParametersAction 页面 | 新类型参数值正确出现（单测直接断言 ParameterValue 类型的呈现视图解析到插件视图） |
| TC-FR6-002 | UI | 多选值 | chips 展示结构存在，原始拼接串存在 |
| TC-FR6-003 | IT | `<build>/api/json` | parameters 数据结构与 Jenkins 惯例一致（不破坏 API 消费方） |
| TC-FR6-004 | UT | `createValue(req, jo)` 收到**字符串** `value`（API 直发 `json` / 浏览器单选提交） | 与 `createValue(String)` 同语义：按 delimiter 重拆成 choices（矩阵仿真发现的巨型 chip 回归） |

### 4.6 声明式 Pipeline 与国际化

| 用例 | 级别 | 步骤 | 预期 |
|---|---|---|---|
| TC-DECL-001 | IT | `pipeline { agent any; parameters { smartBoolean / smartCheckbox / smartSelect(source: shellSource(…, timeoutSeconds, cacheTtlSeconds)) / smartSelect(source: httpSource(…, responseType)) } }` 首跑注册参数，再提交其构建表单 | 参数定义逐字段一致（controls、minSelected、selectMode、filterable、来源类型 / 超时 / TTL / 响应类型）；门控默认开时受控参数可见；提交后 `params` 取到提交值（多选按列表顺序拼接） |
| TC-NFR5-001 | UI | 分别以 `Accept-Language: en-US` / `zh-CN` 打开任务配置页与构建页 | 五个 `config.jelly` 的字段标题随语言切换，zh_CN 页面无未翻译英文标题；每个 "?" 帮助按钮指向对应语言的帮助片段（`_zh_CN.html`）且可访问；构建页过滤占位符为中文 |

### 4.7 安全（对应 §6 的自动化部分）

| 用例 | 级别 | 步骤 | 预期 |
|---|---|---|---|
| TC-SEC-002 | UI | 恶意选项值（`<script>alert(1)</script>`、`"><img src=x onerror=alert(1)>`、`</span><svg onload=alert(1)>`）分别经 Shell 源、HTTP 源（jsonArray / textLines）、复选框选项、失败源的 stderr 和参数名注入；另走 JS 重试路径（重试后才取到选项）与历史页 | 构建页与历史页的标记中只有转义后的文本，DOM 中不存在被解析出来的 `img` / `svg` / `script` 节点；控件 `value` / `json` 与 chip `title` 仍保持原值，提交值不变 |
| TC-SEC-003 | IT | 矩阵授权下三种用户：只读（Overall/Read + Job/Read）、构建用户（+ Job/Build）、管理员 | 只读：构建页 403、配置页 403、重试端点 403、凭证下拉为空；构建用户：构建页与重试端点可用，配置页 403、凭证下拉为空；仅管理员（Job/Configure）列出凭证 |
| 编码回归 | UT | 响应体中的多字节 UTF-8 字符跨越 8192 字节读取边界；读取中途 IOException | 选项完整无乱码（整体解码）；I/O 异常按连接失败报告，不静默返回空列表 |

### 4.8 性能（NFR-1）

| 用例 | 级别 | 步骤 | 预期 |
|---|---|---|---|
| TC-PERF-001 | PERF | 50 个静态复选框选项 + 缓存命中的动态源 + 未缓存动态源 + 原生参数；预热 5 次后采样 40 次渲染（HtmlUnit 加载，JS 关闭） | 页面加载 P95 < 2000 ms；全过程 Shell 源只执行 1 次 |
| TC-PERF-002 | PERF | 默认超时下执行 `sleep 30`（Shell）与请求 20 秒不响应的桩（HTTP） | 默认值 5 s / 10 s 生效：约 5 s / 10 s 后返回结构化超时错误 |
| TC-PERF-003 | PERF | 冷缓存下 10 个线程同时打开构建页 | 线程无异常；Shell 源只执行 1 次（单飞），每个渲染都拿到选项 |

### 4.9 资源与并发安全（NFR-6，2026-12-06 全场景复验新增；`ResourceLeakTest`）

| 用例 | 级别 | 步骤 | 预期 |
|---|---|---|---|
| TC-RES-001 | IT | `timeoutKillsTheWholeProcessTree`：`sleep 300 & echo $! > pid; sleep 300`，超时 1 s | 返回超时错误；命令启动的子进程随整棵进程树一并终止；无残留进程、无排空线程；整例 < 8 s |
| TC-RES-002 | IT | `overLimitStopsTheProducerImmediately`：`yes`，上限 1024 字节，超时 5 s | 越限后立即终止（< 3 s），而不是被排空到超时；生产者已不在 |
| TC-RES-003 | IT | `backgroundChildLeftByTheCommandIsReaped`：命令立即返回但留下 `sleep 300 &` | 使用命令自身的输出；后台子进程在命令返回后即被回收，不等待它结束（< 3 s） |
| TC-RES-004 | IT | `nothingAccumulatesAcrossShellExecutions`：预热 1 轮后跑 6 轮 × {成功、非零退出、超限、后台残留、超时}，前后比较 | 排空线程 0；没有携带执行标记的进程；`/proc/self/fd` 数量回到基线（+5 以内） |
| TC-RES-005 | IT | `stalledBodyTimesOutAndClosesTheConnection`：桩先发响应头和首块，响应体永不结束，超时设 1 s | 1 s 超时生效（< 4 s）；桩观察到客户端断开；连续 4 次卡住之后共享客户端仍可正常取数、选择器线程数不增 |
| TC-RES-006 | IT | `httpClientsAreSharedAcrossSources`：30 个来源（成功与 401 各半）各取数一次 | `HttpClient-<n>-SelectorManager` 线程至多比之前多 1 个 |
| TC-RES-007 | IT | `overlappingRendersOfAnUncachedSourceShareOneExecution`：TTL=0，8 个线程同时 `fetch`（命令先 `sleep 1` 再写标记文件） | 8 个调用全部拿到选项，标记文件只有 1 行；之后到达的调用仍重新求值 |
| TC-RES-008 | IT | `repeatedRendersDoNotRetainHeap`：真实 HTTP 客户端对 JenkinsRule 发 600 次请求（240 次构建页渲染，含未缓存 Shell 源、失败源、未缓存 HTTP 源；240 次重试端点；120 次任务页），每 100 次后 `System.gc()` 取堆占用 | 第 1 轮到最后一轮 GC 后的堆增长 < 16 MiB；未缓存源确实每次渲染都执行；无残留线程与进程 |
| TC-RES-009 | IT | `aDrainThreadThatDoesNotEndNeverStallsTheCleanup`：两个人造排空线程，其中一个永不结束；以两种顺序各清理一次 | 每次清理 1.5–3.5 s（两段预算）后返回，**绝不无限等**；测试线程自身在线闩打开后结束 |
| TC-RES-010 | IT | `aLeftoverTheCheapLookupCannotSeeIsFoundByTheThoroughOne`：真实命令留下 `sleep 300 &`，300 ms 后才退出（退出瞬间读线程必已阻塞在 `read()` 里）；用晚于子进程的标记让按时间的查找看不见它，再清理 | 先断言真实读线程在退出 300 ms 后仍阻塞；第二次（全量）查找找到并杀掉子进程，真实读线程随之得到 EOF 结束；清理 < 4 s；无残留 |
| TC-RES-011 | IT | `anEnvironmentThatIsNotPublishedYetIsWaitedFor`：用可替换的读取器依次给出 空 → 截断（1 字节）→ 空 → 完整环境；再给出永不发布、以及完整但无标记的环境 | 空或截断的环境被重读直到发布；永不发布时 200 ms 后放弃；完整环境（无论有无标记）只读一次 |
| TC-RES-012 | IT | `aChildForkedRightBeforeTheCommandReturnsIsAlwaysReaped`：32 个忙等线程制造 CPU 争用，经真实 `fetch` 执行 300 次 `printf ok; sleep 300 &`（fork 之后命令立刻返回） | 每次执行都拿到选项；每次执行后无带标记的进程、无排空线程存活；没有任何一次走到 1 s 的兜底路径（单次 < 900 ms） |

> **对照（先有失败证据）**：TC-RES-001…007 曾原样放到 v0.1.0（`b250d19`）的源码上运行：001 子进程存活；002 5002 ms 才停止；003 子进程不被回收；004 90 s 内跑不完；005 **配置 1 s 超时却卡了 30.5 s**（直到桩自己放弃）并返回"不是合法 JSON"而非超时；006 30 个来源产生 30 个选择器线程；007 8 个并发渲染排队执行了 8 次。TC-RES-009…012 对应的是**发布候选件**（`e019877`，仅未打 tag）上在线复验时发现的问题：20 次构建页渲染里第 1 次用了 **603.16 s**——恰好是探针命令留下的 `sleep 600` 的寿命；同一现象随后在线上被追捕复现（第 306 次执行漏 1 个）。修复后的实测值见 §5.1 的 EN-A / EN-D 记录。

## 5. 本机真实 Jenkins 端到端验证（EN-B / EN-C / EN-D，脚本化 + 真实浏览器）

> EN-B 凭据从 `.local/jenkins.env` 读取；REST 一律 `-u <user>:<apiToken>`(Basic——该实例以 API Token 作 Bearer 头会被当作匿名拒绝)。以下步骤同时是验收演示脚本。

**E-0 部署**：`mvn package` 产物 `target/*.hpi` → 通过 Plugin Manager API 上传安装 → 重启 → 断言插件 active 且无启动错误日志。（2026-12-06 升级到 0.1.1 时改为覆盖 `plugins/*.jpi` + 重启，见 TC-UPG-E01。）

| 用例 | 场景 | 验证点 |
|---|---|---|
| TC-FR1-E01 | 种子 Job：声明式 Pipeline 使用 smartBoolean + 受控 string/checkbox | 浏览器勾选/取消，关联参数即时显隐；分别以两种状态构建，Parameters 页与 console 中 params 与预期一致（未勾选时无受控参数） |
| TC-FR1-E02 | Replay 上一次构建 | 重放构建参数记录与预期一致 |
| TC-FR2-E01 | smartCheckbox 多选 | 构建后 Parameters 页 chips 展示 + `params.ENV` 值正确 |
| TC-FR3-E01 | smartSelect(shell)：`git ls-remote` 或 `ls` 类命令 | 下拉出现命令输出；输入过滤生效 |
| TC-FR3-E02 | shell 失败命令 | 表单内联错误，其他参数仍可提交构建 |
| TC-FR3-E03 | cacheTtl=60 | 连续两次打开表单，命令仅执行一次（控制台/标记文件） |
| TC-FR4-E01 | smartSelect(http)：指向可公开访问的 JSON 接口 + 凭证库 bearer | 下拉取值正确；Jenkins 凭证库中创建的 token 被使用 |
| TC-FR4-E02 | http 401 | 内联错误呈现 |
| TC-FR5-E01 | 截图对比：安装前后 Build With Parameters | 现代化布局生效；原生参数排版正常 |
| TC-FR5-E02 | 关闭样式开关 | 页面回到原生样式 |
| TC-FR5-E03 | 混排页（原生+全部新类型） | 全部可填写提交，构建成功 |
| TC-FR6-E01 | 构建历史 Parameters 页 | 新类型取值正确展示（布尔徽章/多值 chips/超长截断） |
| TC-FR6-E02 | API 消费方 | `api/json` 参数数据符合惯例，与脚本消费兼容 |
| TC-SIM-E01 | 业务仿真：发布流水线（原生 string/boolean + smartBoolean 审批门 + smartCheckbox + smartSelect×2：shell / http+bearer）混排 | 全链路：构建页现代布局与审批联动隐藏（`field-disabled`+`display:none`）；全参数提交后 console/历史页/api/json 三方一致；审批关闭时受控参数不进提交动作（D1）；Replay 后历史页逐位一致；凭据明文不出现在任何页面/日志（TC-SEC-001 回归） |
| TC-SIM-E02 | 全场景参数矩阵：16 参数 = 原生 string/boolean/choice + 两态门×2（默认开/关）+ smartCheckbox×4（默认选中+minSelected、无默认可空、`\|` 元字符分隔符、248 字符超长选项）+ smartSelect(shell)×3（单选+过滤 / 多选+TTL 缓存 / 失败源）+ smartSelect(http)×4（jsonArray+bearer、jsonPath+basic、textLines 无鉴权、恒 401） | 提交场景×3：满配数组（顺序保留）/ 关门+空选（D1 + `(empty)` 标记 + 隐藏免除 minSelected）/ 预拼接字符串（按分隔符重拆）；页面断言 10/10 + 场景断言 39/39 |
| TC-DECL-E01 | 声明式 Pipeline（EN-C）：`pipeline { agent any; parameters { smartBoolean(controls) + string + choice + smartCheckbox(minSelected) + smartSelect(source: shellSource(…, cacheTtlSeconds)) + smartSelect(source: httpSource(…, authType: 'bearer', credentialsId)) } }` | 首跑 SUCCESS 且六个参数全部注册；构建页出现全部参数与三类来源的选项；结构化表单提交后 console 逐项等于提交值；历史页徽章 + chips 正确 |
| TC-REG-E01~E03 | 安装 → 禁用 → 启用 → 卸载 → 重装全周期（EN-C，每步重启） | 见 §7"真实环境"表 |
| TC-RES-E01 | 在线资源探针（EN-D）：`res-probe` 的 7 个来源各代表一种执行结果——后台残留（`sleep 600 &`）、超时、超限、响应体卡住、响应头慢、响应体超限、未缓存 bearer——连续渲染构建页 20 次，前后在**真实控制器 JVM** 上取堆（`jcmd GC.run` / `GC.heap_info`）、文件描述符数、线程数与线程转储、容器内进程列表 | 五类错误均为内联错误（无 500）；单次渲染约等于三个 1 s 超时之和，**无一次超过 6 s**；排空线程 0、无残留进程、无带执行标记的进程；`HttpClient` 选择器线程数 = 全控制器不同超时值的个数；描述符与线程数回到基线；GC 后堆增长 ≤ 48 MiB；桩确认每次卡住都被客户端断开 |
| TC-RES-E02 | 未缓存 Shell 源被 20 个并发请求渲染（EN-D） | 20 个页面都拿到选项；标记文件行数 ≤ 5（重叠的渲染共享执行） |
| TC-BR-001 | 真实浏览器（EN-D：无头 Chrome + DevTools 协议，真实坐标点击）：声明式 Job 的审批门 | 真实点击取消勾选后 5 个受控参数整行隐藏并带 `field-disabled`；core 的 `buildFormTree` 结果不含这些参数；门本身保持可见；重新勾选后恢复 |
| TC-BR-002 | 真实浏览器：单选下拉 | 点击展开（3 个选项）；输入 "REL" 只剩大小写不敏感的匹配项；点选后 radio 选中、列表收起、按钮回显所选项、原默认项取消 |
| TC-BR-003 | 真实浏览器：多选下拉 | 未配 `defaultValue` 时无预选；勾选即时回显；回显按**列表顺序**而非点击顺序；取消勾选生效；点击组件外部与 Esc 均收起 |
| TC-BR-004 | 真实浏览器：点真正的 Build 按钮提交 | 新构建的控制台逐项等于页面上的取值；`api/json` 每个参数一个字符串、多选已拼接；历史页 true 徽章 + chips；提交过程无弹窗 |
| TC-BR-005 | 真实浏览器：最少勾选（自由风格 Job，REGIONS `minSelected=1`） | 门关闭（组被隐藏）时直接提交：无告警，构建的环境变量里**没有** REGIONS（隐藏即不提交）；门打开且全部取消勾选后点 Build：弹出告警、无入队；重新勾选后可提交 |
| TC-BR-006 | 真实浏览器：重试（渲染时来源返回 500） | 内联错误 + 重试按钮、无取值控件；点击重试后错误被可用的下拉替换（3 个选项），且只触发 1 次强制执行；重试后选中的值进入构建；快速连点只执行 1 次 |
| TC-BR-007 | 真实浏览器：重试一个持续失败的来源 | 仍为错误态（无取值控件）；文案来自端点并按浏览器语言显示（中文系统上为"命令退出码为 3: …"，按钮为"重试"）；重试标志已清除 |
| TC-BR-008 | 真实浏览器：恶意值（选项值、参数名、错误信息含 `<script>` / `<img onerror>` / `<svg onload>`） | DOM 中不存在被解析出来的 `img` / `svg` / 内联 `script`；恶意值只作为文本出现；过滤、选择、重试、门控切换全程无弹窗；提交后构建收到原样的值与参数名；历史页转义显示 |
| TC-BR-009 | 真实浏览器：页面无累积 | 12 次加载后文档数 / 节点数 / 监听器数持平；同一页面 40 次门控切换 + 20 次开合下拉 + 40 次按键后节点数与监听器数持平 |
| TC-BR-010 | 真实浏览器：Replay（Pipeline） | Replay 页只有脚本编辑器、没有参数表单（core 行为）；点 Run 重跑后新构建的参数与原构建逐项相同；历史页徽章 + chips 正常；原因标记为 replay |
| TC-UPG-E01 | **在线升级**（EN-B，2026-12-06：用户自己的实例，登录后才可操作）：实例原装 11-04 的私有快照（版本号 `0.1.0-SNAPSHOT`），以覆盖 `.jpi` + 重启的方式升到 0.1.1；升级前做空闲检查、13 个既有 Job 的配置与页面快照、`JENKINS_HOME` 整目录备份；在升级前种入两个只含原生参数的 Job 作为"既有 Job"的对照 | 插件 `0.1.1` active；磁盘上的 Job 配置与备份逐字节一致；Jenkins 经 API 序列化的配置在抹掉插件自身的版本标注后与升级前逐字节一致；每个 Job 的构建页 / 历史页可渲染，智能控件数 = 智能定义数；来源不可达时为内联错误 + 重试（页面本身完好）；只含原生参数的 Job 配置不变且可带参构建 |
| TC-UPG-E02 | 既有 Job 的业务回归：升级前写的合法语法定义（脚本式 `properties()` / 声明式 `parameters {}` / 自由风格）+ 流水线仍用已废弃符号 `shell(` / `http(` 的 Job | 合法语法的 Job 带参构建：环境变量、`api/json`、历史页（徽章 / chips）与预期一致；来源地址已失效的自由风格 Job 仍可构建；用废弃符号的 Job 再次运行时在 `parameters` 步骤**快速失败**并给出指明符号与类的报错（非挂起、无崩溃、无 SEVERE）——属 0.1.0 之前的符号更名，非本次缺陷 |
| TC-SEC-E01 | 真实安全域（登录后才能操作，匿名无任何权限）：匿名访问构建页 / `reloadOptions`（正常与失败来源）/ 触发构建 / `api/json`，错误令牌，正确令牌 | 匿名一律 403 且来源不被执行、失败来源的信息不外泄；错误令牌 401；正确令牌 200 |
| TC-DEF-E01 | 未提交参数的语义对照（控制 Job：原生 `string` + `smartCheckbox` + `smartSelect` 同在一个声明式流水线里）：全部提交 / 只提交原生 / 只提交智能 | 已提交的值同时到达环境变量与 `params.X`；未提交的参数 `params.X` 回退到配置的默认值；环境变量按 Jenkins 对未提交参数的规则处理——**原生与智能类型表现一致**（插件不改变流水线语义） |

### 5.1 执行记录

#### EN-B（本机真实 Jenkins 2.580.2-lts）

| 日期 | 用例 | 结果 | 证据（实例上的 Job / 留档） |
|---|---|---|---|
| 2026-11-03 | TC-FR1-E01/E02、TC-FR2-E01、TC-FR3-E01/E02/E03 | PASS | Job `smart-fr1-e2e`、`smart-fr2-e2e`、`smart-fr3-e2e` / `-err` / `-cache`；构建日志与页面断言 |
| 2026-11-04 | TC-FR4-E01/E02 | PASS | Job `smart-fr4-e2e`、`smart-fr4-401`；`python:3-alpine` stub + 凭证库 bearer |
| 2026-11-04 | TC-FR5-E01/E02/E03 | PASS | Job `smart-fr5-mixed`；杀开关经 script console 切换实测（off→零注入、原生页仍可提交）；截图 `.local/screenshots/fr5-*.png`（本机留档，不入库） |
| 2026-11-04 | TC-FR6-E01/E02 | PASS | Job `smart-fr6-e2e`；截图 `fr6-params.png`；api/json 逐字段断言、无 `choices` 泄漏 |
| 2026-11-04 | TC-SIM-E01（含 D1、Replay、SEC-001 回归） | PASS | Job `smart-sim-release` builds #1–#4；stub 容器 `fr6-stub`（bearer 保护）；截图 `sim-build-page.png`；Post-JS DOM 断言 `sbpd-card` ×6、`field-disabled` ×2 |
| 2026-11-04 | TC-SIM-E02（全场景参数矩阵） | PASS | Job `smart-sim-full` builds #1–#4（stub 扩展四类端点 + 凭据 `fr4-basic-e2e`）；驱动脚本 `.local/sim-matrix.sh`（未入库）；Post-JS DOM：16 块全 `sbpd-card`、2 块默认 `field-disabled`+`display:none`、失败源内联错误；截图 `sim-full-params.png`。**发现并修复 Bug**（补单测 TC-FR6-004）：`createValue(req,jo)` 收到字符串值未按分隔符重拆 → 历史页巨型 chip；修复后 `mvn verify` 72/72，全矩阵重跑 10/10 + 39/39 |
| 2026-11-04 | **用户反馈 UI 修复轮**（TC-UI-FIX-01/02/03）：①隐藏范围扩到整条 `f:entry` 行（原只藏参数块 → 空标题行残留）；②多选 smartSelect 重设计为常规单行下拉（去确认按钮、勾选即时回显、外部点击/Esc 关闭、选项正常字号 + 新增 `css/smart-params.css` 复选框字号）；③`sbpd-actions` 改挂表单最后一个非 smartSelect 的 primary 按钮（原"第一个 primary"错挂下拉面板导致 flex 毁布局/巨型按钮）并保持文档流 | PASS | `mvn verify` 72/72（新增断言：条目行同步隐藏、无 confirm 按钮、即时回显拼接值、actions 挂点不在组件内）；真实浏览器 DOM：门关时 REGIONS/SERVICES 整行 `display:none`、门开时整行可见；截图 `ui-fix-closed/open/dropdown.png`；UI 修复后全矩阵重跑 10/10 + 39/39 |
| 2026-12-06 | **实例升级到 0.1.1**：TC-UPG-E01、TC-UPG-E02、TC-SEC-E01、TC-DEF-E01 | PASS | 实例原装的是 11-04 的私有快照（`0.1.0-SNAPSHOT (private-11/04/2026 06:41)`，hpi `c58a6839…`，来源符号更名之前的构建）。**升级前**：队列 0、忙碌执行器 0；13 个既有 Job 经 API 取出的 `config.xml` 与页面快照；`JENKINS_HOME` 整目录备份（213 MB / 4050 个条目，`.local/user/backup/`，本机留档）；种入两个只含原生参数的 Job 作对照（7/7）。**升级** = 覆盖 `.jpi` + 重启（约 1 分钟）。**升级后**：插件 `0.1.1` active，已安装文件就是通过了全部验证的构建 `922c0c8d…`，展开目录清单 `Plugin-Version: 0.1.1`；13 个 Job 的磁盘文件有 11 个与备份逐字节一致，另 2 个（脚本式 `properties()`，测试期间自己运行过）只差 Jenkins 写的插件版本标注 `@0.1.0-SNAPSHOT` → `@0.1.1`；13 个 Job 经 API 序列化的配置在抹掉该标注后与升级前**逐字节一致**；构建页 / 历史页全部可渲染，39 个智能控件与 39 个智能定义一一对应；来源地址已失效的 Job（HTTP 源指向早已不存在的容器）显示内联错误 + 重试。**业务回归**：`smart-fr1-e2e`（脚本式门控，两种门状态）、`smart-fr2-e2e`（声明式）、`smart-ui-check2`、`smart-fr5-mixed`（自由风格 + Shell 源）带参构建的环境变量 / `api/json` / 历史页逐项正确；`smart-fr4-e2e` 两个来源都不通仍可构建。**废弃符号**：7 个 Job 的流水线仍写 `shell(` / `http(`；实跑 `smart-fr3-cache` 11 秒内 FAILURE，报错 `no known implementation of class …SmartSelectSource is using symbol 'shell'`（指明符号与类）。升级以来唯一的一条 SEVERE 就是这次实跑，由阶段视图扫描器记录。**安全域**：匿名访问构建页 / `reloadOptions`（正常与失败来源）/ 触发构建 / `api/json` 均 403，错误令牌 401，持令牌 200。**对照**（控制 Job `ctl-defaults`：原生 `string` + `smartCheckbox` + `smartSelect` 同在一条声明式流水线里）：全部提交时环境变量与 `params.X` 都等于提交值；只提交一部分时，未提交者的 `params.X` 回退到默认值（`a` / `staging` / `native-default`），**环境变量为空——原生与智能完全一致**（Jenkins 对所有参数类型的规则，插件没有改变流水线语义） |
| 2026-12-06 | 同一实例上重跑 EN-C / EN-D 的套件（`.local/user/`：由 `gen.py` 从 `.local/e2e/` 生成的带认证变体，断言不减；本套件独享一个桩 `:8098`）：安装阶段检查、TC-DECL-E01、TC-FR4-E01 / E02、TC-SEC-001、TC-NFR5-001（在线）、TC-SIM-E02、TC-RES-E01 / E02、TC-REG-E01~E03、TC-PERF-001 / 003、TC-BR-001…010 | PASS | 安装阶段 **75/75**（声明式 `deploy-release` 六个参数注册并取值；21 个字段标题随 `Accept-Language` 切换；凭据明文不出现在页面 / console / 控制器日志）；矩阵 **55/55**；TC-RES-E01 / E02 **19/19**（真实控制器 JVM：20 次渲染 3.12–3.16 s；GC 后堆 119 → 117 MiB、描述符 349 → 354、线程 93 → 95、排空线程 0、选择器线程 1 → 3、无残留进程、无带标记进程、桩 `/stall` 20 次命中 / 20 次断开；20 个并发渲染共享 1 次执行）；全周期（每步重启）：禁用 13/13、启用 15/15、卸载 13/13、重装 14/14，智能定义随插件隐去与恢复、卸载期间磁盘配置保留（19 处类名），各阶段无提及本插件的 SEVERE；TC-PERF-001 在线 p50=69 ms、p95=75 ms、max=76 ms，冷缓存 10 并发只执行 1 次；真实浏览器 **69/69**（真实 Build 按钮提交、最少勾选告警 `参数 "REGIONS"：至少需要勾选 1 项。` 否决提交、重试恢复且连点只执行 1 次、恶意值只作文本、Replay）。证据 `.local/user/out/`（本机留档，不入库） |
| 2026-12-06 | 本轮**测试脚本自身**的假信号（均非插件缺陷，如实记录） | — | ① `GET config.xml` 给外部插件提供的类标注 `plugin="…@版本"`，升级前后必然不同 → 配置比对必须抹掉该标注，或直接比对磁盘文件与备份；② API 的 `parameterDefinitions[].type` 是简名（`SmartBooleanParameterDefinition`），不是全限定名；③ 未提交的参数**没有环境变量**、只有 `params.X` 回填默认值，是 Jenkins 对所有参数类型的规则——控制 Job 证实原生与智能一致（`smart-fr2-e2e` 的脚本读环境变量，所以不提交 ENV 时打印 `ENV=[]`，属预期）；④ 错误令牌得到 401（要求重新登录）而不是 403；⑤ 生成器把 shell 注释写进了 `.mjs`；⑥ 一行正则没照顾行首的变量。每一条都先查清原因再改脚本，没有为了变绿放宽任何与插件相关的断言 |

#### EN-A（自动化）

| 日期 | 用例 | 结果 | 证据 |
|---|---|---|---|
| 2026-11-04 | 全量回归（用户反馈 UI 修复轮之后） | PASS | `mvn verify` 72/72（含 FR-6 新增 `SmartParameterValueTest` 5 例），SpotBugs 无告警 |
| 2026-12-06 | 发布前复核：新增 `SecurityTest`（TC-SEC-002 / TC-SEC-003 + HTTP 响应体编码回归，6 例）、`PerformanceTest`（TC-PERF-001~003，3 例）、`DeclarativePipelineTest`（TC-DECL-001）、`LocalizationTest`（TC-NFR5-001） | PASS | `mvn clean verify` 92/92（手写 60 例 + 父 POM 注入 32 例），SpotBugs 0 告警（Docker `maven:3.9-eclipse-temurin-21`，JDK 21）。TC-PERF-001（50 个静态选项 + 缓存命中的 shell 源 + 未缓存 shell 源 + 原生参数，预热 5 次后采样 40 次）：页面加载 p50=328 ms、p95=371 ms、max=463 ms；仅表单文档往返 p50=66 ms、p95=75 ms、max=89 ms；全程 Shell 源只执行 1 次。TC-PERF-002：默认超时下 Shell `sleep 30` 于 5002 ms 中止、HTTP 于 10096 ms 中止。TC-PERF-003：10 线程冷缓存并发打开表单，Shell 源只执行 1 次。GitHub CI 在 JDK 17 / 21 双矩阵上重跑 |
| 2026-12-06 | 复核发现并修复（每项先有失败用例或真实实例证据，修复后全量回归通过） | PASS | ① **声明式符号冲突**：`pipeline { parameters { … } }` 里 `source: shell(command: …, timeoutSeconds: 10)` 被解析到 core 的 `hudson.tasks.Shell`（`@Symbol("shell")`，报 "Invalid parameter timeoutSeconds"）；脚本式 `properties([...])` 恰好按类型解析，此前所有 Pipeline 用例都没暴露 → 来源符号更名为 `shellSource` / `httpSource`（决策 D7），并新增 `DeclarativePipelineTest` 跑真实指令。② **"重试"按钮从未可用**：`smart-select.js` 的 `jobFullName()` 正则未容忍 `location.pathname` 的前导 `/`，任务名恒为空，点击只会得到 "Unknown job: retry from its build page"；此前的用例只直接调用端点 → 修复正则，新增走真实 click → `fetch` → DOM 路径的用例。③ **双重转义**：`index.jelly` 中 `h.escape(...)` 与 Jelly 默认转义叠加，来源错误信息与下拉回显值会显示成 `&lt;…` → 去掉冗余转义。④ **配置页标题**：`%Cache TTL (seconds)` 被 Jelly 当作 MessageFormat 参数；`.properties` 里带空格的键未转义，导致 "Default Value / Default Checked / Minimum Selected / Select Mode / Response Type" 永不翻译 → 键改为驼峰或转义空格。⑤ **NFR-5 补齐**：新增 5 组 `config.properties` / `config_zh_CN.properties` 与 27 个 `help*_zh_CN.html`。⑥ **权限收紧**：重试端点由 `Item.READ` 改为同时要求 `Item.BUILD`（TC-SEC-003）。⑦ **编码**：HTTP 响应体逐块解码会破坏跨 8192 字节读取边界的中日韩字符 → 整体读入后一次解码；读取中途的 I/O 异常不再被吞成空选项。⑧ **帮助文本漂移**（仍称 HTTP 源为未来特性、多选需要"确认"按钮）→ 修正。⑨ 文档：README 首图过期、依赖说明、SSRF 说明、REQUIREMENTS §10.1 的 Map 写法、TEST_PLAN 用例矩阵 → 修正 |
| 2026-12-06 | 全场景复验：新增 `ResourceLeakTest`（TC-RES-001…008，8 例）；`SecurityTest` 的编码用例改走带上限的响应体订阅器 | PASS | `mvn clean verify` **100/100**（手写 68 例 + 父 POM 注入 32 例），SpotBugs 0 告警（同一 Docker JDK 21 环境）。同一组用例在 v0.1.0 上全部失败（见 §4.9 对照），修复后实测：超时后子进程随进程树终止（整例 1.02 s）；越限的输出源 63 ms 停止；命令留下的后台子进程被回收（取数 41 ms）；30 次各类执行后描述符 266 → 266；响应体卡住 1005 ms 超时且连接关闭，随后共享客户端仍可取数；30 个来源的选择器线程 0 → 1；8 个并发渲染 1 次执行；600 次真实请求（240 次构建页渲染，含未缓存 Shell 源、失败源、未缓存 HTTP 源与 240 次重试）后 GC 后堆占用六轮均为 94 MiB |
| 2026-12-06 | 发布候选件在线复验发现 603 s（见 EN-D）之后的根因修复：新增 TC-RES-009…012（4 例，`ResourceLeakTest` 共 12 例） | PASS | `mvn clean verify` **104/104**（手写 72 例 + 父 POM 注入 32 例），SpotBugs 0 告警（同一 Docker JDK 21 环境）。实测：排空线程永不结束时，两种 join 顺序下的清理各 2015 / 2006 ms 后返回；按时间的查找看不见的残留被全量查找回收（清理 2017 ms），阻塞在 `read()` 里的真实读线程随之得到 EOF；未发布的环境被重读直到发布，永不发布则 201 ms 放弃；32 个忙等线程下 300 次"fork 之后立刻返回"的执行，子进程全部当场回收，最慢一次 172 ms；越限 64 ms 停止；后台残留 14 ms 回收；30 次执行后描述符 266 → 266；响应体卡住 1004 ms 超时；30 个来源的选择器线程 0 → 1；600 次请求后 GC 后堆六轮均为 94 MiB。TC-PERF-001：页面加载 p50=314 ms、p95=374 ms、max=404 ms |

#### EN-C（一次性真实 Jenkins 2.580.2-lts，0.1.0 构建）

| 日期 | 用例 | 结果 | 证据 |
|---|---|---|---|
| 2026-12-06 | TC-REG-E01 / E02 / E03、TC-REG-002 / 003 / 004（安装 → 禁用 → 启用 → 卸载 → 重装，每步重启） | PASS | 临时容器 `sbp-reg`（54 个基线插件，不含本插件）；驱动脚本 `.local/e2e/run.sh`，各阶段 p0 8/8、安装 74 项中 73 PASS（唯一 FAIL 是 DOM 对比的规范化范围不足，补全后重算一致，见下）、禁用 13/13、启用 14/14、卸载 13/13、重装 14/14。要点：安装前原生 Job 基线已留存；安装后原生 Job 的 `config.xml` 不变（仅多出 Jenkins 自己写的空 `<actions/>`），构建页去掉插件注入的一个 `<link>` 和一个 `<script>` 并规范化 Jenkins 内部状态值（静态资源哈希、会话 crumb、构建历史分页计数与"下一个构建号"、搜索框可见性、用量统计页脚）后**逐字节一致**，任务首页等其余页面零注入；禁用后 `active=False enabled=False`：页面正常、原生参数 Job 可带参构建、智能定义从 Job 上消失而原生参数保留、插件端点 404、零注入；启用后全部恢复并可构建；卸载（`doUninstall` 返回 302，立即 `deleted=True`）后插件 `absent`：原生 Job 的 `config.xml` 与安装后逐字节相同且可构建、仅原生参数的声明式 Job 正常、混排 Job 只剩原生 `NOTIFY` 且页面无 500、磁盘 `config.xml` 仍保留智能定义（19 处类名）；重装后智能定义恢复并可构建；各阶段 SEVERE 计数均为 0，全程无与本插件相关的 SEVERE / WARNING |
| 2026-12-06 | TC-DECL-E01、TC-FR4-E01 / E02、TC-SEC-001、TC-NFR5-001（在线部分） | PASS | 声明式 `deploy-release`：首跑 SUCCESS 并注册 6 个参数（`smartBoolean` + `string` + `choice` + `smartCheckbox(minSelected)` + `smartSelect(shellSource, cacheTtlSeconds)` + `smartSelect(httpSource, bearer)`），构建页出现全部选项，结构化表单提交后 console = `approved=true release=v1.5.0 tier=green regions=cn-north,cn-east branch=release/1.4 service=api-gateway,billing`，历史页徽章 + chips 正确。混排 `reg-mixed`（shell 单选、失败源 `exit 3`、jsonPath + Basic、jsonArray + Bearer 多选、无认证 401）：两处内联错误，其余参数正常提交。Bearer 密钥与 Basic 口令不出现在构建页、历史页、console 与控制器日志。`curl -H 'Accept-Language: zh-CN'` 下 21 个字段标题全部切换为中文（如 `minSelected=最少勾选数`、`selectMode=选择模式`），帮助片段与过滤占位符为中文；`en-US` 下为英文 |
| 2026-12-06 | TC-PERF-001 / TC-PERF-003（在线测量） | PASS | curl `time_total` ×30（预热 3 次）：p50=30 ms、p95=35 ms、max=54 ms；重启后冷缓存 10 并发打开构建页：Shell 源只执行 1 次，10 个渲染均拿到选项 |
| 2026-12-06 | README 配图 | — | `docs/img/build-page.png` 换成 0.1.0 构建在 EN-C 上用无头 Chrome 重拍的声明式 Job 构建页（旧图摄于 11-04 的 UI 修复之前，还带着"隐藏后残留空标题行"的问题） |

#### EN-D（一次性真实 Jenkins 2.580.2-lts + 真实浏览器，2026-12-06 全场景复验）

环境：按 EN-C 的做法重建的临时容器 `sbp-reg`（本插件依赖闭包的 51 个插件 + `workflow-aggregator`，不含本插件；匿名全权限；主机桩 `.local/e2e/stub.py`，容器内经 `host.docker.internal:8099` 访问）；浏览器为 Windows 侧的无头 Chrome（独立 profile），由 Node 经 DevTools 协议驱动（`.local/e2e/browser.mjs`，真实鼠标坐标点击、真实按键、告警框经协议观察并关闭）。所用构建由本次修复后的源码产出（版本号尚为 0.1.0，hpi SHA-256 `7c5271cb…`），与 0.1.1 发布件的代码差异仅为版本号。

| 日期 | 用例 | 结果 | 证据 |
|---|---|---|---|
| 2026-12-06 | 复验发现并修复的资源问题（每项先在 v0.1.0 上跑出失败用例，见 §4.9 对照） | PASS | ① **超时只杀 shell 本身**：`destroyForcibly()` 不波及子进程，超时命令留下的进程一直留在控制器上 → 以环境变量标记一次执行的全部进程，超时 / 超限 / 中断时自最深的子孙向上逐层 TERM → KILL（决策 D8）。② **命令留下的后台进程无人回收**：JDK 在进程退出时会关闭本端的管道（前提是没有读线程正阻塞在 `read()` 里，见下方发布候选件一行），所以不能靠 EOF 判断有无残留 → 命令正常返回后同样按标记清查并回收；清查只读 `/proc/<pid>/stat`，仅对开始时间不早于本次执行的进程读环境；不借用 core 的 `ProcessTree.killAll`（它对每个进程 TERM 后最多等 5 秒，在没有 init 回收的 PID 命名空间里每次都白等满）。③ **HTTP 响应体卡住会一直占着渲染线程**（JDK 的请求计时器到响应头为止；实测 1 秒超时卡了 30.5 秒）→ `sendAsync` + 一个覆盖建连 / 响应头 / 响应体的 deadline + 带上限的响应体订阅器，到点 `cancel`（桩实测连接被关闭）。④ **每个 HTTP 来源各持一个 `HttpClient`**（各占一个选择器线程和一个连接池，30 个来源 = 30 个常驻线程）→ 按连接超时值共享。⑤ **TTL=0 的并发渲染排队串行重跑**（8 个渲染 8 次）→ 等待中的调用共享正在进行的执行结果（决策 D9）。⑥ 输出越限后要被排空到超时才停止 → 约 50 ms 内终止；stdin 启动后即关闭；排空线程命名、结束即释放描述符。⑦ 重试按钮连点会触发两次强制执行 → 在途期间忽略。文档同步：REQUIREMENTS（FR-3 / FR-4 行为规范、NFR-6、D8 / D9）、README、命令帮助文本（命令必须自行结束） |
| 2026-12-06 | TC-REG-E01 / E02 / E03、TC-REG-002 / 003 / 004（安装 → 禁用 → 启用 → 卸载 → 重装，每步重启） | PASS | `.local/e2e/run.sh`：p0 8/8、安装 74 项中 73 PASS（1 项是 DOM 对比：规范化没覆盖"用量统计到期的页脚"这一时间相关的变体，修正后在当前抓取和合成的"到期页脚"变体上均逐字节一致，规范化结果三份都是 92925 字节）、禁用 13/13、启用 15/15、卸载 13/13、重装 14/14；各阶段 SEVERE 为 0，全程无与本插件相关的 SEVERE / WARNING。禁用后智能定义从 Job 上消失而原生参数保留、端点 404、零注入；卸载期间**磁盘上的** `jobs/reg-mixed/config.xml` 仍有 19 处智能类名（此时 `GET config.xml` 返回 0——那是内存对象的序列化，不代表磁盘），重装后恢复并可构建 |
| 2026-12-06 | TC-SIM-E02（全场景参数矩阵，移植到 0.1.x 的符号与桩） | PASS | `sim-full`（16 参数）builds #1–#4：页面断言 10/10 + 结果断言 39/39 + 提交 3/3 = **55/55**（结构化 JSON 提交的返回码是 201 Created） |
| 2026-12-06 | 发布候选件（`e019877`，hpi `cd114f81…`）全新实例复验：p0、安装、矩阵、在线资源探针 TC-RES-E01 | **FAIL → 已修复** | p0 8/8、安装 74/74（`version=0.1.1`）、矩阵 55/55；TC-RES-E01 **18/19**：`res-probe` 20 次渲染 min 3.12 s、中位 3.13 s、**max 603.16 s**（第 1 次），其余 18 项通过（GC 后堆 94 → 72 MiB、描述符 238 → 243、线程 93 → 93、排空线程 0、选择器线程 1 → 3、无残留）。**追查**：603 ≈ 600 + 3，正好是探针命令留下的 `sleep 600` 的寿命；旧候选件上追捕 306 次执行复现 1 次，线程转储显示：请求线程停在 `awaitDrained` 的 `Thread.join`；两个排空线程阻塞在原生 `read()` 并各自持有 `ProcessPipeInputStream` 的监视器；JDK 自己的 `process reaper` 线程停在 `processExited()`（*waiting for monitor entry*）——读线程阻塞在 `read()` 里时，JDK 无法关闭本端管道。**排除**（均有证据）：不是时钟回拨——漏网那次 shell 写下的 pid 文件 mtime 与子进程启动 tick 的换算值相差 −5.8 ms，落在对照组（200 次，−7.1…+7.7 ms）之内，且 185 s 的 10 Hz 采样没有任何跳变；也不是读错误（对照实验 0 次）。**根因**：进程的环境变量要到 `execve` 末尾才发布，而按环境变量识别进程的查找在命令返回后不到 1 ms 就开始；照 `find()` 的顺序做 5000 次实验，12 次（0.24%，与线上 1/306 吻合）读到刚 fork 的子进程的**空环境**而不认领它。**修复**：空或截断的环境等到发布完（≤ 200 ms）；等待排空线程有界（共享 1 s 预算，换算成毫秒——旧代码把纳秒当毫秒传给 `join`）；读线程仍阻塞则做全量查找；仍找不到记 WARNING；查找的时间基准改用与进程启动时间同一个 tick 时钟。新增 TC-RES-009…012 |
| 2026-12-06 | TC-RES-E01 / E02（在线资源探针） | PASS | `res-probe` 20 次渲染（每次 7 个来源）：3.11–3.13 s，无一次挂住。JVM（pid 7）前后对比：GC 后堆 71 → 71 MiB、描述符 242 → 243、线程 88 → 92、排空线程 0、选择器线程 3（全控制器只有 1 s / 5 s / 10 s 三种超时值）、容器内无 `sleep` / `yes` 残留、无带执行标记的进程、最后一次留下的后台子进程已消失；桩：`/stall` 20 次命中、20 次客户端断开。经重试端点单独计时：后台残留 23 ms、超时 1.027 s、超限 74 ms、响应体卡住 1.013 s、响应头慢 1.011 s、2 MiB 响应体 12 ms、正常 10–57 ms。20 个并发渲染未缓存来源：**1 次**执行，20/20 个页面拿到选项 |
| 2026-12-06 | TC-BR-001 … TC-BR-010（真实浏览器） | PASS | **69/69**。真实 Build 按钮提交的构建 #5 控制台 = `approved=true release=v2.0.0-browser tier=blue regions=cn-north branch=release/1.4 service=api-gateway,billing`；最少勾选的告警否决（`参数 "REGIONS"：至少需要勾选 1 项。`）且未入队；重试恢复且连点只执行 1 次；中文系统上错误文案与按钮均已本地化（"命令退出码为 3: …"、"重试"）；恶意值在真实 DOM 中只作文本、无弹窗；12 次加载后文档 / 节点 / 监听器 = 6 / 833 / 201 完全持平，同一页面 40 次门控切换 + 20 次开合 + 40 次按键后仍为 833 / 201；Replay 的构建 #6 与 #5 参数逐项相同。截图 9 张 + `browser-results.json` 在 `.local/e2e/out/browser/`（本机留档，不入库） |
| 2026-12-06 | TC-PERF-001 / TC-PERF-003（在线复测） | PASS | curl ×30（预热 3 次）：p50=64 ms、p95=71 ms、max=89 ms；重启后冷缓存 10 并发打开构建页：Shell 源执行 1 次，10 个渲染均拿到选项 |
| 2026-12-06 | **最终复验**：根因修复后的源码（即 0.1.1 发布提交的内容，hpi SHA-256 `922c0c8d…`）在**又一套全新实例**上完整重跑：p0 → 安装 → 矩阵 → 在线资源探针 → 追捕 → 真实浏览器 → 全周期 → 性能 → 日志 | PASS | p0 8/8；安装 **74/74**（`version=0.1.1`）；矩阵 **55/55**；TC-RES-E01 / E02 **19/19**（20 次渲染 3.13–3.15 s；GC 后堆 95 → 95 MiB、描述符 238 → 243、线程 94 → 95、排空线程 0、选择器线程 3、无残留进程、无带执行标记的进程、桩 `/stall` 20 次命中 / 20 次断开；20 个并发渲染共享 1 次执行）；**追捕 3000 次执行 0 次漏网**（约 4 分 50 秒，结束后残留 0；旧候选件是 306 次漏 1 次）；真实浏览器 **69/69**；禁用 13/13、启用 15/15、卸载 13/13、重装 14/14；TC-PERF-001 在线 p50=69 ms、p95=75 ms、max=78 ms，冷缓存 10 并发只执行 1 次；全程无与本插件相关的 SEVERE / WARNING。日志 `.local/e2e/out/final-*.log`（本机留档，不入库） |
| 2026-12-06 | 复验过程中修正的**测试环境与脚本**问题（均非插件缺陷，如实记录以免日后误判） | — | ① 桩的 chunked 分帧写错（声明 2 字节却只给 1 字节），使"响应体卡住"在线上提前以 `ProtocolException` 失败 → 修正后单独验证为 1.013 s 超时且桩看到断开（单测用的是 JDK `HttpServer`，一直是真实覆盖）；② 一次性实例的初始化脚本有两处 Groovy 写法错误（传了类而不是实例；`InstallState` 的包名），每次启动报一条 WARNING——实例实际处于等价的匿名全权限默认状态，上述结果不受影响，修正后启动日志干净；③ **启用插件要调用 `makeEnabled`**：`makeDisabled?value=false` 对已禁用且未加载的插件返回 200 却不做任何事（`.jpi.disabled` 标记不删），旧脚本因此出现过一次"启用未生效"的假失败；④ DOM 对比的规范化 → `normalize.py`；⑤ 探针查 JVM 进程号时匹配到了自己的命令行；⑥ 浏览器脚本：CSS 类名里的 `!` 需转义、取 crumb 那次请求的会话 cookie 要保存、断言需兼顾浏览器语言；⑦ 认识更正：自由风格任务里被隐藏的参数**没有**环境变量（只有 Pipeline 的 `params.X` 回填默认值），Pipeline 的 Replay 没有参数表单 |

## 6. 安全、性能与资源用例

| 用例 | 自动化覆盖 | 验证点 |
|---|---|---|
| TC-SEC-001 | `bearerTokenSentAndNeverLeaked`（TC-FR4-005）+ E2E TC-SIM-E01 / TC-DECL-E01 回归 | 凭证不回显：config.jelly 回读、页面源码、构建日志中无明文凭据（grep 断言） |
| TC-SEC-002 | `SecurityTest`（§4.7） | XSS：选项值 `<script>alert(1)</script>` 等经 shell/http 注入，表单与历史页均转义显示 |
| TC-SEC-003 | `SecurityTest`（§4.7） | 权限：无 Configure 权限用户无法修改数据源命令/URL、看不到凭证；无 Build 权限无法触发来源重跑 |
| TC-SEC-004 | 文档确认（README「Security notes / 安全说明」、`help-url` 帮助片段、REQUIREMENTS NFR-2④） | SSRF 面文档化确认，二期白名单 |
| TC-PERF-001 | `PerformanceTest.buildPageRenderLatency` + EN-C 在线测量 | 表单渲染（含 50 静态选项 + 缓存命中的动态源）P95 < 2s |
| TC-PERF-002 | `PerformanceTest.defaultTimeoutsAreEnforced` | 超时配置生效：shell 5s / http 10s 默认值被遵守 |
| TC-PERF-003 | `PerformanceTest.concurrentFormOpensExecuteSourceOnce` + EN-C 在线测量 | 并发打开表单 ×10：无命令风暴（TTL 缓存单飞）、无线程错误 |
| TC-RES-001 … 004 | `ResourceLeakTest`（§4.9）+ EN-D 在线探针 TC-RES-E01 | Shell 源：超时 / 越限 / 中断时整棵进程树终止，命令留下的后台进程在返回后回收；线程、描述符、进程回到基线 |
| TC-RES-005 / 006 | `ResourceLeakTest`（§4.9）+ EN-D 在线探针 | HTTP 源：一个 deadline 覆盖建连 / 响应头 / 响应体，超时即取消并关闭连接；客户端按超时值共享，线程数不随来源数量增长 |
| TC-RES-007 | `ResourceLeakTest.overlappingRendersOfAnUncachedSourceShareOneExecution` + `PerformanceTest.concurrentFormOpensExecuteSourceOnce` + EN-D 在线探针 | 并发渲染共享执行：TTL>0 经缓存，TTL=0 经在途共享 |
| TC-RES-008 | `ResourceLeakTest.repeatedRendersDoNotRetainHeap` + TC-BR-009（真实浏览器）+ EN-D 在线探针 | 重复渲染不累积堆、DOM 节点与事件监听器 |
| TC-RES-009 … 012 | `ResourceLeakTest`（§4.9）+ EN-D 在线探针（最终发布件上的 3000 次追捕，见 §5.1） | 清理有界：排空线程不结束也不无限等；按时间的查找看不见的残留由全量查找回收并释放读线程；刚 fork 的子进程等到环境发布再判断；fork 后立刻返回的命令重复执行无漏网 |

## 7. 回归红线验证（"不破坏"）

自动化（EN-A）：

| 用例 | 自动化覆盖 | 验证点 |
|---|---|---|
| TC-REG-001 | `mixedPageSubmitsAllTypesWithJs`（TC-FR5 系列） | 同一 Job 混排原生 string/choice/boolean + 新类型：全部渲染、提交、取值正确 |
| TC-REG-002 | EN-C 全周期逐阶段比对 | 仅原生参数的 Job：安装插件前后 `config.xml` 无 diff、构建行为一致 |
| TC-REG-003 | EN-C 禁用 / 卸载阶段 | 禁用插件后：页面正常、原生参数 Job 正常 |
| TC-REG-004 | EN-C `reg-decl-native`（仅原生参数的声明式 Pipeline，逐阶段带参构建） | 声明式 Pipeline（不用新参数）语法解析与执行不受影响 |
| TC-REG-005 | `persistedValuesSurviveXStreamRoundTrip`（TC-FR6 系列）+ EN-C 卸载/重装阶段 | 插件序列化兼容：旧版配置 XML 在新版本可读（字段演进只增不删） |
| TC-REG-006 | `mvn verify` SpotBugs + access-modifier-checker | SpotBugs / 基线一致性随构建强制通过 |

真实环境（EN-C，`jenkins/jenkins:2.580.2-lts` 临时容器，每一步重启后检查）：

| 用例 | 验证点 |
|---|---|
| TC-REG-E01 | 部署插件前后，既有 Job（原生参数）Build With Parameters 页 DOM 对比：除插件注入的一个 `<link>` 和一个 `<script>` 外逐字节一致（Jenkins 内部状态值——静态资源哈希、会话 crumb、构建历史分页计数、用量统计页脚——规范化后比较）；其余页面零注入 |
| TC-REG-E02 | 禁用 / 卸载插件后 Jenkins 启动无错误，原生参数 Job 的 `config.xml` 不变且可带参构建（含仅原生参数的声明式 Job）；引用了智能参数的 Job 页面不报 500、原生参数保留；卸载期间磁盘 `config.xml` 保留智能定义，重装后恢复（卸载期间保存任务配置会丢弃这些定义——README 已说明） |
| TC-REG-E03 | Jenkins 系统日志每个阶段均无 SEVERE 记录 |
| TC-REG-E04 | 操作要点（EN-D 复验确认）：重新启用插件要调用 `pluginManager/plugin/<name>/makeEnabled`——`makeDisabled?value=false` 对已禁用且未加载的插件返回 200 但不删除 `.jpi.disabled` 标记；判断卸载期间智能定义是否保留要看**磁盘上**的 `config.xml`（此时 `GET config.xml` 是内存对象的序列化，不含无法加载的类） |

真实环境周期在 EN-C（0.1.0）、EN-D（0.1.1 代码：2026-12-06 复验与最终复验）与 EN-B（用户自己的实例，升级到 0.1.1 之后）各完整执行了一遍，记录见 §5.1。

## 8. 出口准则（Definition of Done，一期）

1. §4 全部自动化用例通过（`mvn verify` 绿，含 SpotBugs）；
2. §5 E2E 用例在真实 Jenkins 全部通过，附截图/记录；
3. §7 回归红线全部通过；
4. 插件在真实 Jenkins 上安装、启用、禁用、卸载全程无系统级错误；
5. 文档（README + REQUIREMENTS + TEST_PLAN）与实现一致。

### 8.1 达成情况（2026-12-06，对应插件 0.1.0）

| 准则 | 状态 | 依据 |
|---|---|---|
| 1. §4 自动化用例全部通过 | 达成 | `mvn clean verify` 92/92，SpotBugs 0 告警（§5.1 EN-A） |
| 2. §5 E2E 全部通过并留档 | 达成 | EN-B（11-03 / 11-04）与 EN-C（12-06）记录见 §5.1；截图在 `docs/img/` |
| 3. §7 回归红线全部通过 | 达成 | 自动化映射 + EN-C 安装 → 禁用 → 启用 → 卸载 → 重装全周期 |
| 4. 安装、启用、禁用、卸载全程无系统级错误 | 达成 | EN-C 各阶段 SEVERE 计数为 0，无本插件相关 WARNING |
| 5. 文档与实现一致 | 达成 | README / REQUIREMENTS / TEST_PLAN / CHANGELOG 同步至 0.1.0 |

### 8.2 达成情况（2026-12-06，对应插件 0.1.1，全场景复验之后）

| 准则 | 状态 | 依据 |
|---|---|---|
| 1. §4 自动化用例全部通过 | 达成 | `mvn clean verify` **104/104**（新增 TC-RES-001…012），SpotBugs 0 告警（§5.1 EN-A） |
| 2. §5 E2E 全部通过并留档 | 达成 | EN-B、EN-C 之外新增 EN-D：全周期、参数矩阵 55/55、在线资源探针 19/19、**真实浏览器** 10 组场景 69/69；发布件源码在又一套全新实例上最终复验全部通过（3000 次追捕 0 漏网）；并按用户要求把用户自己的实例从私有快照升级到 0.1.1，**完整业务套件在该实例上再跑一遍全部通过**（安装 75/75、矩阵 55/55、探针 19/19、浏览器 69/69、全周期）；截图在 `docs/img/` 与本机 `.local/e2e/out/`、`.local/user/out/` |
| 3. §7 回归红线全部通过 | 达成 | 自动化映射 + EN-C / EN-D 两遍安装 → 禁用 → 启用 → 卸载 → 重装全周期 |
| 4. 安装、启用、禁用、卸载全程无系统级错误 | 达成 | EN-D 各阶段 SEVERE 计数为 0，无本插件相关 WARNING；用户实例上全周期各阶段同样为 0 |
| 5. 文档与实现一致 | 达成 | README / REQUIREMENTS / TEST_PLAN / CHANGELOG 同步至 0.1.1 |
| 6. 无资源泄漏（NFR-6，本次复验新增） | 达成 | TC-RES-001…012 自动化 + EN-D 在线探针：进程、线程、描述符、连接、堆在重复执行后均回到基线；001…007 在 v0.1.0 上、009…012 在发布候选件上各有失败证据（后者是线上一次 603 s 的构建页）；清理本身有界 |

## 9. 风险与测试关注点

| 风险 | 测试对策 |
|---|---|
| Shell 源在控制器执行的安全面 | SEC/权限用例 + 文档明示；二期沙箱 |
| 前端组件与核心/其他插件 JS 冲突 | 回归 E01/E03 + FR5-003 降级用例 |
| 弱网下动态源拖慢表单 | PERF 用例 + 默认超时与内联错误呈现 |
| 多选值拼接语义与用户预期偏差 | 需求决策 D2 已固化；文档与 UI 描述保持一致 |
| 引用智能参数的 Job 在插件被禁用 / 卸载后的加载 | EN-C 实测（见 §5.1）：原生参数保留、页面正常、磁盘配置不变、重装即恢复；README 说明卸载期间不要保存任务配置 |
| 来源符号与其它插件冲突（符号是全局命名空间） | `DeclarativePipelineTest` 跑真实声明式指令；新增或改名 `@Symbol` 时先全局检索同名符号（决策 D7） |
| 来源执行留下的进程 / 线程 / 描述符 / 连接 / 堆在控制器上长期累积 | TC-RES-001…012（001…007 在 v0.1.0 上有失败用例作对照，009…012 在发布候选件上有 603 s 的线上证据）+ EN-D 在真实 JVM 上的在线探针；新增来源类型时必须沿用 `SmartSelectSource` 的"单次执行 + 在途共享"与有界的执行时限；清理里的任何等待都必须有界并换算对单位 |
| 未缓存来源（`cacheTtlSeconds = 0`）被高频访问 | TC-RES-007 / TC-PERF-003 / TC-RES-E02：并发渲染只执行一次；文档建议为耗时的来源配置缓存 |
| 验证脚本自身给出假信号（启用接口不生效、桩的分帧错误、探针匹配到自己、按错对象下断言……） | 只采信"修复前失败、修复后通过"的用例；在线探针先用重试端点逐个来源单独计时，确认每个场景确实被触发；假信号连同原因记入 §5.1，避免日后再踩 |

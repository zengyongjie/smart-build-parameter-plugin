# Smart Build Parameter Plugin 测试验证文档

- **版本**: v1.0（一期实现定稿，对应 [需求文档](./REQUIREMENTS.md) v1.0 / 插件 0.1.0）
- **日期**: 2026-12-06（初稿 2026-11-03）
- **核心原则**: ① 新功能稳定可用；② **不得破坏 Jenkins 原有框架与功能**（回归红线，见 §7）。

---

## 1. 目的与范围

验证 REQUIREMENTS.md 中 FR-1 ~ FR-6 与 NFR-1 ~ NFR-5 的正确实现，以及插件与 Jenkins 核心及既有功能的兼容性。覆盖四层测试：**单元/集成（自动化）→ UI 结构（自动化）→ 真实 Jenkins 端到端（脚本化）→ 回归（自动化 + 真实实例）**。

## 2. 测试环境

| 环境 | 用途 | 说明 |
|---|---|---|
| EN-A 自动化测试 | 单元 / JenkinsRule 集成 / UI 结构断言 / 安全 / 性能 / 声明式 Pipeline / 国际化 | Docker `maven:3.9-eclipse-temurin-21` 内 `mvn verify`（复用 `~/.m2` 缓存）；JenkinsRule 每类启动内存 Jenkins；GitHub CI 在 JDK 17 / 21 双矩阵上重跑 |
| EN-B 本机真实 Jenkins | 端到端 / 回归冒烟 / 截图 | 用户已部署：`http://localhost:8080`（WSL Docker，admin）。API Token 等敏感信息**不写入仓库文档**，从仓库未跟踪文件 `.local/jenkins.env` 读取（`JENKINS_URL` / `JENKINS_USER` / `JENKINS_TOKEN`） |
| EN-C 一次性真实 Jenkins | 安装 / 禁用 / 启用 / 卸载 / 重装回归、声明式 E2E、在线性能 | 与 EN-B 同镜像（`jenkins/jenkins:2.580.2-lts`）的临时容器 `sbp-reg`（`http://127.0.0.1:8090`，匿名管理员、跳过 Setup 向导），挂独立 JENKINS_HOME，只装入本插件硬依赖闭包 + `workflow-aggregator`；第三方系统由宿主机桩模拟。用完即弃，不触碰 EN-B。驱动脚本与 Job 定义在 `.local/e2e/`（未入库） |

## 3. 测试策略与用例矩阵

用例编号规则：`TC-<需求号>-<序号>`；级别：`UT`(单元) `IT`(JenkinsRule 集成) `UI`(DOM/结构断言) `E2E`(真实 Jenkins) `REG`(回归) `SEC`(安全) `PERF`(性能)。

| 需求 | 自动化用例（EN-A） | E2E/真实实例用例 |
|---|---|---|
| FR-1 | TC-FR1-001~008 | TC-FR1-E01~E02 |
| FR-2 | TC-FR2-001~007 | TC-FR2-E01 |
| FR-3 | TC-FR3-001~008 | TC-FR3-E01~E03 |
| FR-4 | TC-FR4-001~007 | TC-FR4-E01~E02 |
| FR-5 | TC-FR5-001~003 | TC-FR5-E01~E03 |
| FR-6 | TC-FR6-001~004 | TC-FR6-E01~E02 |
| 声明式 Pipeline | TC-DECL-001 | TC-DECL-E01 |
| 国际化（NFR-5） | TC-NFR5-001 | — |
| 回归红线 | TC-REG-001~006（映射见 §7） | TC-REG-E01~E03（EN-C 全周期） |
| 安全 / 性能 | TC-SEC-002~003、TC-PERF-001~003（见 §6） | TC-SEC-001 回归、TC-PERF-001/003 在线测量 |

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

## 5. 本机真实 Jenkins 端到端验证（EN-B / EN-C，脚本化）

> EN-B 凭据从 `.local/jenkins.env` 读取；REST 一律 `-u <user>:<apiToken>`(Basic——该实例以 API Token 作 Bearer 头会被当作匿名拒绝)。以下步骤同时是验收演示脚本。

**E-0 部署**：`mvn package` 产物 `target/*.hpi` → 通过 Plugin Manager API 上传安装 → 重启 → 断言插件 active 且无启动错误日志。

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

#### EN-A（自动化）

| 日期 | 用例 | 结果 | 证据 |
|---|---|---|---|
| 2026-11-04 | 全量回归（用户反馈 UI 修复轮之后） | PASS | `mvn verify` 72/72（含 FR-6 新增 `SmartParameterValueTest` 5 例），SpotBugs 无告警 |
| 2026-12-06 | 发布前复核：新增 `SecurityTest`（TC-SEC-002 / TC-SEC-003 + HTTP 响应体编码回归，6 例）、`PerformanceTest`（TC-PERF-001~003，3 例）、`DeclarativePipelineTest`（TC-DECL-001）、`LocalizationTest`（TC-NFR5-001） | PASS | `mvn clean verify` 92/92（手写 60 例 + 父 POM 注入 32 例），SpotBugs 0 告警（Docker `maven:3.9-eclipse-temurin-21`，JDK 21）。TC-PERF-001（50 个静态选项 + 缓存命中的 shell 源 + 未缓存 shell 源 + 原生参数，预热 5 次后采样 40 次）：页面加载 p50=328 ms、p95=371 ms、max=463 ms；仅表单文档往返 p50=66 ms、p95=75 ms、max=89 ms；全程 Shell 源只执行 1 次。TC-PERF-002：默认超时下 Shell `sleep 30` 于 5002 ms 中止、HTTP 于 10096 ms 中止。TC-PERF-003：10 线程冷缓存并发打开表单，Shell 源只执行 1 次。GitHub CI 在 JDK 17 / 21 双矩阵上重跑 |
| 2026-12-06 | 复核发现并修复（每项先有失败用例或真实实例证据，修复后全量回归通过） | PASS | ① **声明式符号冲突**：`pipeline { parameters { … } }` 里 `source: shell(command: …, timeoutSeconds: 10)` 被解析到 core 的 `hudson.tasks.Shell`（`@Symbol("shell")`，报 "Invalid parameter timeoutSeconds"）；脚本式 `properties([...])` 恰好按类型解析，此前所有 Pipeline 用例都没暴露 → 来源符号更名为 `shellSource` / `httpSource`（决策 D7），并新增 `DeclarativePipelineTest` 跑真实指令。② **"重试"按钮从未可用**：`smart-select.js` 的 `jobFullName()` 正则未容忍 `location.pathname` 的前导 `/`，任务名恒为空，点击只会得到 "Unknown job: retry from its build page"；此前的用例只直接调用端点 → 修复正则，新增走真实 click → `fetch` → DOM 路径的用例。③ **双重转义**：`index.jelly` 中 `h.escape(...)` 与 Jelly 默认转义叠加，来源错误信息与下拉回显值会显示成 `&lt;…` → 去掉冗余转义。④ **配置页标题**：`%Cache TTL (seconds)` 被 Jelly 当作 MessageFormat 参数；`.properties` 里带空格的键未转义，导致 "Default Value / Default Checked / Minimum Selected / Select Mode / Response Type" 永不翻译 → 键改为驼峰或转义空格。⑤ **NFR-5 补齐**：新增 5 组 `config.properties` / `config_zh_CN.properties` 与 27 个 `help*_zh_CN.html`。⑥ **权限收紧**：重试端点由 `Item.READ` 改为同时要求 `Item.BUILD`（TC-SEC-003）。⑦ **编码**：HTTP 响应体逐块解码会破坏跨 8192 字节读取边界的中日韩字符 → 整体读入后一次解码；读取中途的 I/O 异常不再被吞成空选项。⑧ **帮助文本漂移**（仍称 HTTP 源为未来特性、多选需要"确认"按钮）→ 修正。⑨ 文档：README 首图过期、依赖说明、SSRF 说明、REQUIREMENTS §10.1 的 Map 写法、TEST_PLAN 用例矩阵 → 修正 |

#### EN-C（一次性真实 Jenkins 2.580.2-lts，0.1.0 构建）

| 日期 | 用例 | 结果 | 证据 |
|---|---|---|---|
| 2026-12-06 | TC-REG-E01 / E02 / E03、TC-REG-002 / 003 / 004（安装 → 禁用 → 启用 → 卸载 → 重装，每步重启） | PASS | 临时容器 `sbp-reg`（54 个基线插件，不含本插件）；驱动脚本 `.local/e2e/run.sh`，各阶段 p0 8/8、安装 74 项中 73 PASS（唯一 FAIL 是 DOM 对比的规范化范围不足，补全后重算一致，见下）、禁用 13/13、启用 14/14、卸载 13/13、重装 14/14。要点：安装前原生 Job 基线已留存；安装后原生 Job 的 `config.xml` 不变（仅多出 Jenkins 自己写的空 `<actions/>`），构建页去掉插件注入的一个 `<link>` 和一个 `<script>` 并规范化 Jenkins 内部状态值（静态资源哈希、会话 crumb、构建历史分页计数与"下一个构建号"、搜索框可见性、用量统计页脚）后**逐字节一致**，任务首页等其余页面零注入；禁用后 `active=False enabled=False`：页面正常、原生参数 Job 可带参构建、智能定义从 Job 上消失而原生参数保留、插件端点 404、零注入；启用后全部恢复并可构建；卸载（`doUninstall` 返回 302，立即 `deleted=True`）后插件 `absent`：原生 Job 的 `config.xml` 与安装后逐字节相同且可构建、仅原生参数的声明式 Job 正常、混排 Job 只剩原生 `NOTIFY` 且页面无 500、磁盘 `config.xml` 仍保留智能定义（19 处类名）；重装后智能定义恢复并可构建；各阶段 SEVERE 计数均为 0，全程无与本插件相关的 SEVERE / WARNING |
| 2026-12-06 | TC-DECL-E01、TC-FR4-E01 / E02、TC-SEC-001、TC-NFR5-001（在线部分） | PASS | 声明式 `deploy-release`：首跑 SUCCESS 并注册 6 个参数（`smartBoolean` + `string` + `choice` + `smartCheckbox(minSelected)` + `smartSelect(shellSource, cacheTtlSeconds)` + `smartSelect(httpSource, bearer)`），构建页出现全部选项，结构化表单提交后 console = `approved=true release=v1.5.0 tier=green regions=cn-north,cn-east branch=release/1.4 service=api-gateway,billing`，历史页徽章 + chips 正确。混排 `reg-mixed`（shell 单选、失败源 `exit 3`、jsonPath + Basic、jsonArray + Bearer 多选、无认证 401）：两处内联错误，其余参数正常提交。Bearer 密钥与 Basic 口令不出现在构建页、历史页、console 与控制器日志。`curl -H 'Accept-Language: zh-CN'` 下 21 个字段标题全部切换为中文（如 `minSelected=最少勾选数`、`selectMode=选择模式`），帮助片段与过滤占位符为中文；`en-US` 下为英文 |
| 2026-12-06 | TC-PERF-001 / TC-PERF-003（在线测量） | PASS | curl `time_total` ×30（预热 3 次）：p50=30 ms、p95=35 ms、max=54 ms；重启后冷缓存 10 并发打开构建页：Shell 源只执行 1 次，10 个渲染均拿到选项 |
| 2026-12-06 | README 配图 | — | `docs/img/build-page.png` 换成 0.1.0 构建在 EN-C 上用无头 Chrome 重拍的声明式 Job 构建页（旧图摄于 11-04 的 UI 修复之前，还带着"隐藏后残留空标题行"的问题） |

## 6. 安全与性能用例

| 用例 | 自动化覆盖 | 验证点 |
|---|---|---|
| TC-SEC-001 | `bearerTokenSentAndNeverLeaked`（TC-FR4-005）+ E2E TC-SIM-E01 / TC-DECL-E01 回归 | 凭证不回显：config.jelly 回读、页面源码、构建日志中无明文凭据（grep 断言） |
| TC-SEC-002 | `SecurityTest`（§4.7） | XSS：选项值 `<script>alert(1)</script>` 等经 shell/http 注入，表单与历史页均转义显示 |
| TC-SEC-003 | `SecurityTest`（§4.7） | 权限：无 Configure 权限用户无法修改数据源命令/URL、看不到凭证；无 Build 权限无法触发来源重跑 |
| TC-SEC-004 | 文档确认（README「Security notes / 安全说明」、`help-url` 帮助片段、REQUIREMENTS NFR-2④） | SSRF 面文档化确认，二期白名单 |
| TC-PERF-001 | `PerformanceTest.buildPageRenderLatency` + EN-C 在线测量 | 表单渲染（含 50 静态选项 + 缓存命中的动态源）P95 < 2s |
| TC-PERF-002 | `PerformanceTest.defaultTimeoutsAreEnforced` | 超时配置生效：shell 5s / http 10s 默认值被遵守 |
| TC-PERF-003 | `PerformanceTest.concurrentFormOpensExecuteSourceOnce` + EN-C 在线测量 | 并发打开表单 ×10：无命令风暴（TTL 缓存单飞）、无线程错误 |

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

## 9. 风险与测试关注点

| 风险 | 测试对策 |
|---|---|
| Shell 源在控制器执行的安全面 | SEC/权限用例 + 文档明示；二期沙箱 |
| 前端组件与核心/其他插件 JS 冲突 | 回归 E01/E03 + FR5-003 降级用例 |
| 弱网下动态源拖慢表单 | PERF 用例 + 默认超时与内联错误呈现 |
| 多选值拼接语义与用户预期偏差 | 需求决策 D2 已固化；文档与 UI 描述保持一致 |
| 引用智能参数的 Job 在插件被禁用 / 卸载后的加载 | EN-C 实测（见 §5.1）：原生参数保留、页面正常、磁盘配置不变、重装即恢复；README 说明卸载期间不要保存任务配置 |
| 来源符号与其它插件冲突（符号是全局命名空间） | `DeclarativePipelineTest` 跑真实声明式指令；新增或改名 `@Symbol` 时先全局检索同名符号（决策 D7） |

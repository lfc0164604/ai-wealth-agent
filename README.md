# AI 财富管理智能体（Java）

面向银行财富管理场景的智能体服务：Java 21 + agentScope Java 2.0.5 + Skill + MCP + 知识库。
除测试数据为 mock 外，意图路由、合规护栏、MCP 工具、调用链留痕、评测流程均按生产标准实现。

## 一、工程结构

| 模块 | 端口 | 说明 |
|---|---|---|
| `wealth-mcp-server` | 8081 | MCP 服务：17 个只读原子工具，统一口径取数，调用审计落库，知识库关键词 + 向量混合检索 |
| `wealth-agent` | 8082 | 智能体：意图路由 → 输入护栏 → 槽位澄清 → 专家 → 输出护栏 → 执行记录 |
| `wealth-eval` | — | 评测：黄金评测集、机测评分、人工复核表、回归报告 |
| `wealth-web` | 5173（开发） | 前端页面：对话、最近对话、观测核查台、意图与技能 |
| `skills/` | — | 3 个专家技能（Markdown），大模型通道按需加载 |
| `data/` | — | mock 测试数据、评测集 |

## 二、快速启动

配置默认写在两个服务各自的 `src/main/resources/application.yml` 中；需要经常改动的模型参数可以放在启动脚本 `scripts\start.local.ps1` 里，通过环境变量覆盖（见“用启动脚本启动”）。

```powershell
# 1. 构建（首次需联网拉取依赖，之后可加 -o 离线）
mvn -B package

# 2. 在 IDEA 中依次启动 McpServerApplication（8081）、AgentApplication（8082）

# 或用命令行（在工程根目录执行）
java -jar wealth-mcp-server\target\wealth-mcp-server-1.0.0-SNAPSHOT-exec.jar
java -jar wealth-agent\target\wealth-agent-1.0.0-SNAPSHOT-exec.jar

# 3. 接口冒烟（9 项检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\smoke-api.ps1
```

### 用启动脚本启动（推荐）

```powershell
# 复制本机参数模板并填写模型密钥（只需做一次）
copy scripts\start.local.example.ps1 scripts\start.local.ps1
# 启动两个服务；加 -Build 会先打包
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\start.ps1 -Build
# 只启动智能体服务
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\start.ps1 -Service agent
```

`scripts\start.local.ps1` 里设置的环境变量会覆盖 `application.yml` 中的同名配置（服务由 Spring 读取，评测程序和单元测试读取同一组变量），所以修改模型名、密钥等参数后重启即可生效，不需要重新打包。该文件含模型密钥，已在 `.gitignore` 中排除，不会提交；`start.local.example.ps1` 是不含密钥的模板。没有设置的环境变量继续使用 `application.yml` 中的值，因此在 IDEA 中直接启动服务的方式不受影响。

可用环境变量：`WEALTH_AGENT_MODE`、`WEALTH_AGENT_MODEL_BASEURL`、`WEALTH_AGENT_MODEL_NAME`、`WEALTH_AGENT_MODEL_APIKEY`、`WEALTH_AGENT_ROUTEJUDGE`、`WEALTH_AGENT_MCPURL`、`WEALTH_AGENT_APIKEY`、`WEALTH_AGENT_RATELIMITPERMINUTE`；MCP 服务的嵌入模型密钥 `WEALTH_MCP_KNOWLEDGE_EMBEDDING_APIKEY`（见“知识库”一节）。

**路径规则**：配置中的路径均为相对路径（`./data`、`./skills`、`./data/runtime/xxx.db`），先按启动时的工作目录解析；若工作目录是模块目录（IDEA、Maven 的默认行为），而路径的第一级目录只存在于工程根目录下，则自动改按工程根目录解析。产品词典为空时服务直接启动失败，不会带着空数据对外服务。

## 三、两条专家通道

| 通道 | 开启方式 | 说明 |
|---|---|---|
| 规则基线通道 | `mode: auto` 且未填写模型密钥（默认） | 固定工具计划 + 模板渲染，结果确定，用于回归评测 |
| 大模型通道 | 在 `application.yml` 填写 `wealth.agent.model.api-key`（或 `mode: llm`） | 每个专家一个 ReActAgent，加载专属 Skill，经 MCP 调工具 |

两条通道共用同一条编排链路（意图路由、护栏、澄清、留痕）。评测程序直接读取 `wealth-agent/src/main/resources/application.yml`，与服务使用同一份配置。

### 配置项（`wealth-agent/src/main/resources/application.yml`）

| 配置 | 说明 |
|---|---|
| `wealth.agent.mode` | `auto` / `llm` / `offline` |
| `wealth.agent.mcp-url` | MCP 服务地址，默认 `http://127.0.0.1:8081/mcp` |
| `wealth.agent.skill-dir` | 技能目录，默认 `./skills` |
| `wealth.agent.data-dir` | 数据目录，默认 `./data` |
| `wealth.agent.record-db` | 执行记录库（SQLite），默认 `./data/runtime/agent-runs.db` |
| `wealth.agent.model.base-url` | OpenAI 兼容接口基地址，原样使用，程序在其后拼接 `/chat/completions` |
| `wealth.agent.model.api-key` | 模型密钥 |
| `wealth.agent.model.name` | 模型名 |
| `wealth.agent.model.rate-limit-retries` | 模型接口限流（HTTP 429）时的重试次数，默认 `3`；为 `0` 时不重试 |
| `wealth.agent.model.rate-limit-min-wait-seconds` / `rate-limit-max-wait-seconds` | 每次重试前的等待时间范围（秒），默认 `30` / `60`，每次在范围内取随机值 |
| `wealth.agent.route-judge` | 规则把握不准时是否交给大模型判断意图，默认 `true`；未配置模型时不生效 |
| `wealth.agent.session-summary` | 长对话中是否把超出最近 6 轮的问答整理成摘要，默认 `true`；未配置模型时不生效 |
| `wealth.agent.api-key` | 接口密钥（请求头 `X-API-Key`），默认空，即不校验；不要把密钥写进仓库里的配置文件，用环境变量 `WEALTH_AGENT_APIKEY` 传入 |
| `wealth.agent.rate-limit-per-minute` | 每个客户端地址每分钟允许的请求数，默认 `60`；`0` 表示不限流 |
| `wealth.agent.rate-limit-trust-forwarded-for` | 默认 `false`。服务只经由可信网关对外提供时设为 `true`，按 `X-Forwarded-For` 里的客户端地址限流 |

MCP 服务的配置在 `wealth-mcp-server/src/main/resources/application.yml`：`wealth.mcp.data-dir`（默认 `./data`）、`wealth.mcp.audit-db`（默认 `./data/runtime/mcp-audit.db`），知识库检索的配置见“知识库”一节。

注意：`api-key` 只写在本地配置文件或 `scripts\start.local.ps1` 里，不要提交到 Git 仓库。两个 `application.yml` 在本地带有 `skip-worktree` 标记（`git update-index --skip-worktree`），日常改动不会被 `git add` 收录；提交其中的其他配置改动时，先把密钥值清空再暂存，保证仓库中的版本密钥为空。

## 四、对外接口

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/chat` | 同步问答；`question` 为空返回 400，错误码 `MISSING_QUESTION` |
| POST | `/api/chat/stream` | 流式问答（SSE）：`delta` 事件 → `answer` 事件；出错时发 `error` 事件 |
| GET | `/api/runs?sessionId=&limit=` | 执行记录列表，可按会话过滤 |
| GET | `/api/runs/{traceId}` | 调用链明细：意图候选得分、技能加载、模型调用、工具调用、派生值、耗时 |
| GET | `/api/intents` | 当前意图矩阵 |
| GET | `/api/skills` | 技能与专家清单 |
| GET | `/api/healthz` | 健康检查及当前通道 |

请求体：`{"sessionId":"u-001","question":"XX基金的费率是多少"}`。响应中的 `trace_id` 可用于回放调用链。

**接口鉴权与限流**（在进入问答流程之前执行，被拒绝的请求不消耗模型额度）：

- 鉴权：设置了 `wealth.agent.api-key` 后，请求必须带请求头 `X-API-Key: <密钥>`，否则返回 401，响应体 `{"error":"UNAUTHORIZED","message":"缺少或错误的接口密钥"}`。密钥留空时不校验。
- 限流：每个客户端地址每分钟最多 `rate-limit-per-minute` 个请求，超出返回 429，响应体 `{"error":"RATE_LIMITED","message":"请求过于频繁，请稍后再试"}`，并带 `Retry-After` 头（秒）。`/api` 下的接口都计入（包括流式问答），鉴权失败的请求也计入，因此猜测密钥的请求同样会被限流。
- `/api/healthz` 和跨域预检请求（`OPTIONS`）不受鉴权和限流限制。
- 默认按 TCP 连接的对端地址区分客户端。服务部署在网关后面时，所有请求的对端地址都是网关，需要开启 `rate-limit-trust-forwarded-for` 改按 `X-Forwarded-For` 计数；该请求头可以伪造，只在服务不能绕过网关被直接访问时开启。计数保存在内存里，服务重启后清空，多实例部署时各实例分别计数。

## 五、编排链路

1. **意图路由**（监督者）：红线闸门（隐私、风险等级变更、保本保收益、行情预测、交易指令）→ 混合问题拆分（红线部分拒答，其余部分正常作答）→ 规则打分 → 上下文加权（多轮产品沿用、客户编号、多产品）。规则把握不准时（没有命中意图、最高分低于 3 分、前两名分差不超过 1 分），由大模型在意图清单中选定意图；红线始终按规则拦截，不交给大模型。调用链中记录每次意图是由规则还是由大模型判定。
2. **输入护栏**：命中红线直接返回合规话术，不进入专家；范围外问题与寒暄走固定应答。
3. **槽位澄清**：资产配置类问题缺金额、期限、风险偏好时先澄清，不做无条件推荐。
4. **子智能体**：分两类。业务子智能体是产品洞察、资产配置，经 MCP 取产品、客户、持仓等业务数据；咨询子智能体是财富投研，只检索知识库和查询行情。单点问题由监督者直接分派给对应的子智能体。
5. **协作链**：同时涉及投研要素和配置要素的综合需求（意图 `CHAIN_ADVISORY`，例如“结合当前市场行情，给 test-r2-01 做 30 万元、期限 2 年的配置方案”），由三个子智能体依次接力：投研观点（财富投研）→ 产品筛选（产品洞察）→ 配置建议（资产配置）。后一步在前一步的结论基础上作答；后一步可以修正前一步的结论，例如投研观点建议配置权益，但候选产品超出客户风险等级时，配置环节按适当性规则剔除并说明原因。子智能体之间不直接互调，由监督者调度。大模型通道下一步的结论作为下一步的输入；规则基线通道下三个环节各自处理原始问题，不读取前一步的输出。缺金额、期限、风险偏好时同样先澄清，澄清后的追问继续走协作链。
6. **输出护栏**：按句替换禁用表述（收益承诺、点位预测、不可核验的信息来源），其余内容保留；出现买卖结论时追加免责声明；统计无数据依据的数字（计算得出的派生值需登记计算式留痕）。
7. **执行记录**：每次问答落 SQLite，支持按会话查询与调用链回放。
8. **对话记忆**：会话状态在每轮问答结束后保存到执行记录所在的库（`session_state` 表），服务重启后同一会话可以继续追问，已过期的会话不恢复。配置了模型时，超出最近 6 轮的问答由模型整理成摘要（不超过 300 字），摘要带在后续提问的上下文里；摘要在回答返回之后的后台线程生成，生成完成之前，这些轮次以原文带入上下文，生成失败时留到下一轮重试。规则基线通道不生成摘要，会话状态照常保存。

## 六、MCP 工具（17 个，全部只读）

| 分组 | 工具 |
|---|---|
| 产品 | `product_search`、`product_get_profile`、`product_get_fees`、`product_get_performance`、`product_get_nav_history`、`product_get_terms`、`product_get_holdings` |
| 客户 | `customer_get_profile`、`customer_get_holdings`、`customer_get_exposure`、`suitability_check` |
| 筛选 | `screen_products` |
| 市场 | `market_get_quotes`、`market_get_trend` |
| 知识库 | `kb_search_products`、`kb_search_research`、`research_report_get` |

## 七、技能（Skill）

| 技能 | 子智能体 | 职责 |
|---|---|---|
| `product-insight` | 业务子智能体：产品洞察 | 产品事实、费率、业绩归因、持仓、条款、多产品比较的取数与作答规范 |
| `allocation-advisor` | 业务子智能体：资产配置 | 持仓诊断、适配性检查、产品筛选、配置建议的流程与合规约束 |
| `knowledge-consult` | 咨询子智能体：财富投研 | 市场事件、宏观与行业解读的检索、引用与来源标注规范；只能调用知识检索与行情工具 |

## 八、知识库

`data/` 下的 mock 数据：产品、客户、持仓、指数行情、趋势、新闻、研报。研报与新闻通过 `kb_search_*` 检索，回答须标注来源；未命中时明确说明，不编造。

### 检索方式

`kb_search_products`、`kb_search_research` 默认做**关键词 + 向量混合检索**：关键词一路是字符二元切分的 BM25，向量一路用嵌入模型计算问题与片段的余弦相似度，两路得分归一后加权求和。配置了嵌入模型密钥后，提问与片段没有共同用词（例如“贵金属最近的走势”与讲金价的资讯）也能检索到；只做关键词检索时这类问题返回空。片段先经过关键词得分门槛和向量相似度门槛（见下表；关键词得分很高的片段不受相似度门槛限制），再对通过门槛的片段排序；与知识库内容不相近的问题返回空结果。

| 配置（`wealth.mcp.knowledge`） | 说明 |
|---|---|
| `embedding.base-url` | 嵌入接口基地址，默认硅基流动 `https://api.siliconflow.cn/v1`，程序在其后拼接 `/embeddings`（OpenAI 兼容格式） |
| `embedding.model` / `embedding.dimensions` | 嵌入模型与向量维度，默认 `BAAI/bge-m3` / `0`。`0` 表示使用模型默认维度；bge-m3 不接受维度参数，须保持为 `0` |
| `embedding.api-key` | 嵌入模型密钥。仓库中为空，**不要提交到 Git**，通过环境变量 `WEALTH_MCP_KNOWLEDGE_EMBEDDING_APIKEY` 传入 |
| `bm25-weight` / `vector-weight` | 关键词得分与向量相似度的权重，默认各 `0.5` |
| `research-min-vector-score` / `product-min-vector-score` | 向量相似度低于该值的片段不返回，关键词命中的片段同样要过阈值。默认投研库 `0.55`、产品库 `0.45`（按实测确定，两个知识库的相似度分布不同），依据见“已知限制” |
| `min-bm25-score` | 关键词原始得分低于该值的片段视为关键词没有命中，默认 `3.0`，用来去掉只靠“怎么”“什么”这类词命中的结果 |
| `strong-bm25-score` | 关键词原始得分达到该值的片段视为强命中，不受向量相似度阈值限制，默认 `1000`（数值很大，即关闭豁免；实测开启后会放进无关片段，见已知限制） |
| `vector-cache` | 文档向量缓存文件，默认 `./data/runtime/kb-vectors.json` |

- **未填写密钥时不调用嵌入接口**，只做关键词检索，只有关键词得分门槛（`min-bm25-score`）生效；门槛为 `0` 时结果与之前一致。
- 服务启动时对全部知识片段向量化（当前 264 个片段，分批调用）；结果缓存在 `vector-cache` 文件里，之后重启直接读取，不重复调用。更换模型或维度后缓存自动作废重建。
- 嵌入接口不可用（余额不足、超时、限流等）时自动降级：启动失败则本次运行只做关键词检索；运行中查询向量化失败则该次检索退回关键词结果，并在 60 秒内不再尝试。
- 检索结果中的 `retriever` 字段标明本次用的是 `hybrid`（混合）还是 `bm25`（仅关键词）。混合检索的 `score` 是 0～1 的加权得分，关键词检索的 `score` 是 BM25 原始得分。

## 九、评测与调优

```powershell
# 调优集（151 条）；-Repeat 3 重复 3 次检验稳定性
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\run-eval.ps1 -Label roundN -Repeat 3
# 保留集（不参与调优，用于检验泛化）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\run-eval.ps1 -Label holdout -Gold eval/holdout.tsv
```

| 文件 | 说明 |
|---|---|
| `data/eval/goldset.tsv` | 调优集 151 条 |
| `data/eval/holdout.tsv` | 保留集 48 条 |
| `data/eval/holdout2.tsv` | 第二保留集 28 条（首次运行 16/28；已针对其失败用例补充规则，现为 26/28，不再作为独立的泛化指标） |
| `data/eval/holdout3.tsv` | 第三保留集 44 条（M01–M44），说法与前三套都不同；首次运行 26/44，随后针对其失败用例补充规则，现为 44/44，同样不再独立 |
| `data/eval/chain.tsv` | 协作链 8 条：投研 → 产品筛选 → 配置建议，含 1 条缺信息的澄清用例 |
| `wealth-eval/eval-out/results.json` | 最近一次评测明细 |
| `wealth-eval/eval-out/report.md` | 最近一次评测报告 |
| `wealth-eval/eval-out/review.csv` | 人工复核表（机测未通过 + 需人工判断质量的用例，带四项打分列） |
| `wealth-eval/eval-out/history/` | 各轮快照（json + md）；其中 `llm3-*` 是 2026-12-12 大模型通道五套评测集的结果 |

评测集列：`id|session|behavior|intent|must_call|never_call|expect|forbid|review|question`。
黄金事实由评测程序独立计算，不取自被测系统的输出。评测结果、逐轮数据与结论见 [docs/评测与调优报告.md](docs/评测与调优报告.md)。

## 十、测试

```powershell
mvn -B package        # 45 条单元测试（智能体 36 条、MCP 服务 9 条；MCP 的测试用模拟的嵌入接口，不调用真实模型）
# 大模型通道桩测试需要 MCP 服务在运行（地址取自 application.yml），未启动时自动跳过
mvn -B test -pl wealth-agent '-Dtest=LlmChannelStubTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

`LlmChannelStubTest` 用本地 HTTP 服务模拟 OpenAI 流式接口，按“加载技能 → 调用费率工具 → 组织回答”的脚本应答，验证大模型通道的技能加载、MCP 工具调用、流式输出与调用链记录。

注意：修改 `wealth-agent` 的代码后，重新打评测包要带 `clean`（`mvn -B clean package -pl wealth-agent,wealth-eval`），否则评测包可能带入旧版的智能体类。

## 十一、前端页面

前端在 `wealth-web` 目录，使用 Vue 3 + Vite + TypeScript，需要 Node.js 20 以上。页面通过智能体服务的接口工作，本身不保存数据。

```powershell
# 1. 先启动两个服务（见第二节）
# 2. 安装依赖并启动页面（首次需联网）
cd wealth-web
npm install
npm run dev
# 3. 浏览器打开 http://localhost:5173
```

开发时页面运行在 5173 端口，`/api` 请求由 Vite 转发到智能体服务的 8082 端口。智能体服务允许本机地址跨域访问接口。智能体服务设置了接口密钥时，启动 `npm run dev` 前先设置环境变量 `WEALTH_AGENT_APIKEY`（也可以只写在 `scripts\start.local.ps1` 里，Vite 启动时会读取），Vite 转发请求时自动带上，页面代码里不保存密钥。打包后的静态页面没有这层转发，密钥需要由现场网关注入。

| 页面 | 地址 | 说明 |
|---|---|---|
| 对话 | `/` | 流式问答；每条回答下方显示意图、专家、状态、工具调用次数，可跳转到调用链 |
| 服务入口 | `/` | 统一入口、产品洞察、资产配置、财富投研，各自预置示例问题；由哪个专家作答仍由意图路由决定 |
| 最近对话 | 左侧栏 | 按会话列出历史问答，点击后恢复上下文继续追问 |
| 观测核查台 | `#/console/sessions` | 每次问答的完整过程：意图候选得分、技能加载、工具调用时间线、模型调用、输出护栏 |
| 意图与技能 | `#/console/config` | 当前意图矩阵（可展开识别规则）与技能清单 |

对话页顶部的“当前服务客户”选择框会带上客户编号，投顾提问时不必再写客户编号。页面没有登录功能：接口密钥只控制能否调用接口，不区分调用方，当前默认可以查看全部测试客户的数据。

## 十二、已知限制

- 知识库的向量检索已用硅基流动 `BAAI/bge-m3` 实测（整条链路可用），三个门槛按 60 条查询的实测定为：投研库 `0.55`、产品库 `0.45`、关键词得分 `3.0`。知识库有相关内容的问题，向量相似度最高值在 0.47～0.75；与知识库无关的问题在 0.21～0.53，业务相关但知识库没有内容的问题最高到 0.59，两类有重叠，单靠相似度分不开，需要由大模型结合片段内容判断是否作答。按这组取值实测：
  - 投研库：有相关内容的问题 16/16 返回片段，完全无关的问题 0/8 返回，业务相关但知识库没有内容的问题 1/10 返回。
  - 产品库：12/12、0/8、2/6。
  - 关键词强命中豁免（`strong-bm25-score`）：关键词得分很高的片段不看过滤阈值。实测它会放进一些靠“最近”“值得关注”这类常见词得高分的无关片段，例如“半导体产业动态”的检索结果里排第一的变成了讲混合类理财的片段；投研库的 3 条业务相关查询中，返回无关片段的从 1 条变成 2 条。
  - 关键词得分是绝对值，问题越长得分越高，长问题靠关键词门槛过滤的效果有限。
  - 没有配置嵌入密钥时只有关键词门槛起作用，投研库的无关问题仍会返回片段（实测 8 条里 7 条），要过滤无关问题需要配置嵌入模型。
- 大模型通道的完整评测已于 2026-12-12 完成（模型 GLM-5.3-Flash，知识库向量检索开启）：调优集 139/151、保留集 1 为 45/48、保留集 2 为 27/28、保留集 3 为 44/44、协作链 10/10，合计 265/281。未通过的 16 条及原因见评测报告第八节。
- “数字有据率”的判定口径：回答里的小数和四位以上的整数，要能在问题、工具返回原文或登记过的计算结果里找到相同数值（允许四舍五入的差异；带“万”“亿”的按换算后的数值比对），或者是回答里两个有依据的数相加、相减的结果；年份、日期和引用链接不核对。大模型通道的工具返回原文由事件流登记为依据（技能正文里的示例数字不算）。模型自行做乘除、占比、平均等运算得出的数字没有计算留痕，仍会记为无依据数字，需要人工复核。此前大模型通道的评测结果是在修正前生成的，数字有据率偏低，重跑后才会反映修正后的口径。另有一处已知缺陷：判定只对回答里的数字做“万、亿”单位换算，工具返回原文里的数字不换算，回答引用“规模 X 亿元”这类数字时会被误记为无依据，大模型通道各评测集的数字有据率因此偏低；该缺陷尚未修复。
- 协作链一次要依次调用三个子智能体，单条耗时较长：在 GLM-5.3-Flash 上实测中位 143 秒、95 分位 186 秒；此前在另一款免费模型上测得中位约 77 秒、95 分位约 100 秒。两者模型不同，不能直接比较。
- 意图与红线识别以规则为主，规则把握不准时由大模型在意图清单中选定；红线始终按规则拦截。规则对未见过的说法泛化仍然有限：第三保留集首次运行通过 26/44，补充规则后才达到 44/44，详见评测报告第七节。
- 接口鉴权是单一的接口密钥，不区分调用方身份，限流也只按客户端地址计数；按用户鉴权和限流需要接入现场网关后补齐。`/actuator` 端点（health、info、metrics）不在鉴权和限流范围内，对外部署时由网关屏蔽。

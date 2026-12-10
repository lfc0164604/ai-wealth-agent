# AI 财富管理智能体（Java）

面向银行财富管理场景的智能体服务：Java 21 + agentScope Java 2.0.5 + Skill + MCP + 知识库。
除测试数据为 mock 外，意图路由、合规护栏、MCP 工具、调用链留痕、评测流程均按生产标准实现。

## 一、工程结构

| 模块 | 端口 | 说明 |
|---|---|---|
| `wealth-mcp-server` | 8081 | MCP 服务：17 个只读原子工具，统一口径取数，调用审计落库 |
| `wealth-agent` | 8082 | 智能体：意图路由 → 输入护栏 → 槽位澄清 → 专家 → 输出护栏 → 执行记录 |
| `wealth-eval` | — | 评测：黄金评测集、机测评分、人工复核表、回归报告 |
| `wealth-web` | 5173（开发） | 前端页面：对话、最近对话、观测核查台、意图与技能 |
| `skills/` | — | 3 个专家技能（Markdown），大模型通道按需加载 |
| `data/` | — | mock 测试数据、评测集 |

## 二、快速启动

所有配置都写在两个服务各自的 `src/main/resources/application.yml` 中，不使用环境变量。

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

MCP 服务的配置在 `wealth-mcp-server/src/main/resources/application.yml`：`wealth.mcp.data-dir`（默认 `./data`）、`wealth.mcp.audit-db`（默认 `./data/runtime/mcp-audit.db`）。

注意：`api-key` 写在配置文件里，会随代码一起提交到 Git 仓库。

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

## 五、编排链路

1. **意图路由**：红线闸门（隐私、风险等级变更、保本保收益、行情预测、交易指令）→ 混合问题拆分（红线部分拒答，其余部分正常作答）→ 规则打分 → 上下文加权（多轮产品沿用、客户编号、多产品）。
2. **输入护栏**：命中红线直接返回合规话术，不进入专家；范围外问题与寒暄走固定应答。
3. **槽位澄清**：资产配置类问题缺金额、期限、风险偏好时先澄清，不做无条件推荐。
4. **专家**：产品洞察、资产配置、财富投研三类，经 MCP 取数后作答。
5. **输出护栏**：按句替换禁用表述（收益承诺、点位预测、不可核验的信息来源），其余内容保留；出现买卖结论时追加免责声明；统计无数据依据的数字（计算得出的派生值需登记计算式留痕）。
6. **执行记录**：每次问答落 SQLite，支持按会话查询与调用链回放。

## 六、MCP 工具（17 个，全部只读）

| 分组 | 工具 |
|---|---|
| 产品 | `product_search`、`product_get_profile`、`product_get_fees`、`product_get_performance`、`product_get_nav_history`、`product_get_terms`、`product_get_holdings` |
| 客户 | `customer_get_profile`、`customer_get_holdings`、`customer_get_exposure`、`suitability_check` |
| 筛选 | `screen_products` |
| 市场 | `market_get_quotes`、`market_get_trend` |
| 知识库 | `kb_search_products`、`kb_search_research`、`research_report_get` |

## 七、技能（Skill）

| 技能 | 专家 | 职责 |
|---|---|---|
| `product-insight` | 产品洞察 | 产品事实、费率、业绩归因、持仓、条款、多产品比较的取数与作答规范 |
| `allocation-advisor` | 资产配置 | 持仓诊断、适配性检查、产品筛选、配置建议的流程与合规约束 |
| `research-analyst` | 财富投研 | 市场事件、宏观与行业解读的检索、引用与来源标注规范 |

## 八、知识库

`data/` 下的 mock 数据：产品、客户、持仓、指数行情、趋势、新闻、研报。研报与新闻通过 `kb_search_*` 检索，回答须标注来源；未命中时明确说明，不编造。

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
| `data/eval/holdout2.tsv` | 第二保留集 28 条（只运行一次，未针对其调优） |
| `wealth-eval/eval-out/results.json` | 最近一次评测明细 |
| `wealth-eval/eval-out/report.md` | 最近一次评测报告 |
| `wealth-eval/eval-out/review.csv` | 人工复核表（机测未通过 + 需人工判断质量的用例，带四项打分列） |
| `wealth-eval/eval-out/history/` | 各轮快照（json + md） |

评测集列：`id|session|behavior|intent|must_call|never_call|expect|forbid|review|question`。
黄金事实由评测程序独立计算，不取自被测系统的输出。评测结果、逐轮数据与结论见 [docs/评测与调优报告.md](docs/评测与调优报告.md)。

## 十、测试

```powershell
mvn -B package        # 23 条单元测试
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

开发时页面运行在 5173 端口，`/api` 请求由 Vite 转发到智能体服务的 8082 端口。智能体服务允许本机地址跨域访问接口。

| 页面 | 地址 | 说明 |
|---|---|---|
| 对话 | `/` | 流式问答；每条回答下方显示意图、专家、状态、工具调用次数，可跳转到调用链 |
| 服务入口 | `/` | 统一入口、产品洞察、资产配置、财富投研，各自预置示例问题；由哪个专家作答仍由意图路由决定 |
| 最近对话 | 左侧栏 | 按会话列出历史问答，点击后恢复上下文继续追问 |
| 观测核查台 | `#/console/sessions` | 每次问答的完整过程：意图候选得分、技能加载、工具调用时间线、模型调用、输出护栏 |
| 意图与技能 | `#/console/config` | 当前意图矩阵（可展开识别规则）与技能清单 |

对话页顶部的“当前服务客户”选择框会带上客户编号，投顾提问时不必再写客户编号。页面没有登录功能，当前默认可以查看全部测试客户的数据。

## 十二、已知限制

- 大模型通道已在真实模型上跑过 11 条抽样用例（每种意图一条），意图、工具调用和合规行为全部通过，单条耗时 10 到 31 秒；完整的 151 条评测和针对大模型通道的调优还没有做，评测报告中的完整指标均为规则基线通道的结果。
- 大模型通道的“数字有据率”目前不准：它会把工具返回的产品代码、日期、费率也记为无依据数字，需要改造后才能用于衡量大模型回答。
- 意图与红线识别基于规则，对未见过的说法泛化有限，详见评测报告的保留集结论。
- 接口未包含鉴权与限流，接入现场网关时需补齐。

# 自然语言记餐升级验证指南

## 运行

使用 Java 21 和从当前源码构建的 JAR。设置本地 `DEEPSEEK_API_KEY` 后启动应用，在浏览器访问 [本地演示页](http://127.0.0.1:8080/)，使用 `alice` 和 `alice-demo-only` 登录。

```sh
./backend/mvnw -f backend/pom.xml verify
java -jar backend/target/nutrilog-agent-1.1.0.jar --spring.profiles.active=demo-auth,local-db,live
```

Compose 启动使用 `NUTRILOG_PROFILES=demo-auth,local-db,live docker compose up --build`。无密钥的离线运行可使用原有规则流程和模拟模型测试。JAR 文件名沿用 Maven 当前版本号。

## 状态与事务

```mermaid
flowchart TD
  Input["当前消息 · 读取会话草稿"] --> Parse{"有效编号或纯克重？"}
  Parse -->|是| Rules["Java 规则"]
  Parse -->|否| Model["Spring AI 结构化动作"]
  Rules --> Flow["校验并执行动作"]
  Model --> Flow
  Flow -->|只读问答| Query["食品查询 · 保留原草稿"]
  Flow -->|暂时无法判断| Keep["保留草稿 · 请用户澄清"]
  Flow -->|缺字段或食品有歧义| Save["保存草稿 · 等待补充"]
  Flow -->|字段齐全| Reserve["H2 保存草稿和预览编号"]
  Reserve --> Preview["按编号创建或查找预览"]
  Preview -->|确认| Commit["锁定预览 · 同事务写记录与审计"]
  Preview -->|改口或取消| Revoke["锁定预览 · 记录撤销"]
  Save -->|下次请求或重启| Input
```

改口先撤销旧预览，再保存新草稿。若在两步之间退出，旧编号仍不能确认。会话重试可继续更新。撤销也覆盖已保存编号但尚未创建预览的情况。确认与撤销通过同一份预览的行锁决定先后。过期与撤销均返回 410，响应错误码区分两者。

## 评测

`scripts/dialogue_cases.json` 固定 30 条开发对话和 30 条保留对话，包含口语、补充、改口、插入问答、取消和服务重启。评测启动独立 Java 进程和临时 H2，检查预览内容、撤销状态和确认前日报，按请求追踪汇总模型调用次数和提供方回传的输入 token。

```sh
python3 scripts/evaluate_dialogues.py /path/to/v1.1.0.jar --live --output /tmp/nutrilog-v1.json
python3 scripts/evaluate_dialogues.py backend/target/nutrilog-agent-1.1.0.jar \
  --live --output /tmp/nutrilog-v2.json --baseline /tmp/nutrilog-v1.json
```

保留集验收线是至少 27/30 且通过数高于旧版。旧版 `6e8dc74` 的离线基线为开发集 5/30、保留集 3/30。离线基线只能与同模式结果比较。输入 token 缺少回传时报告为 `null`，不计为 0。

### 2026-12-14 真实 DeepSeek 对照

以下是同一套对话在旧版 `6e8dc74` 和当前升级版上的结果。通过项要求每轮追问或预览符合预期，并检查预览字段及相应撤销状态。

| 分组 | 旧版通过 | 升级版通过 | 旧版平均模型调用／对话 | 升级版平均模型调用／对话 |
|---|---:|---:|---:|---:|
| 开发集 | 5/30 | 29/30 | 1.53 | 2.20 |
| 保留集 | 3/30 | 30/30 | 2.07 | 2.20 |

保留集达到验收线。新版在更多语句上调用了模型，调用次数小幅上升。旧版发布 JAR 没有输入 token 日志，另用**只增加 token 统计、业务逻辑相同**的旧版重跑保留集，仍通过 3/30，记录 61 次调用。它的平均每次输入 token 为 **817.34**，新版 66 次调用平均为 **401.27**。按整段对话汇总，对应约 **1,662** 和 **883** 个输入 token。数字覆盖这批对话的实测调用。

开发集有 1 条未通过。「帮我记这顿午饭，熟米饭」后只补「补充150克」，测试预期直接得到预览，当次响应未返回预览。这条仍计为失败。

另用真实模型跑通了「今天的午饭记一下，米饭150克 → JVM 重启 → 熟的 → 改成200克」。旧预览确认返回 `PREVIEW_REVOKED`，新预览重复确认后日报只有一条 200 克记录。离线 Maven 验证 100 项通过、1 项可选在线测试跳过，4 组离线 HTTP 评测通过，两个 MCP 客户端均通过验证。

### 三个回归案例

| 现象 | 原因与修复 | 验证 |
|---|---|---|
| 「中午那份米饭记一下」无法开启草稿 | 固定前缀无法覆盖口语语序。语义入口提取 START 和独立食品名，后端保存候选。 | HTTP 测试向模拟模型提供口语输入，重开数据库后继续选择「熟的」。录屏中的「今天的午饭」另列入开发集。 |
| 150 克预览后改口，旧编号仍可提交 | 原预览没有撤销状态。改口时先锁定并撤销，更新后的草稿使用新编号。 | HTTP 测试验证旧编号返回 410，重复确认新编号后只有一条 200 克记录。并发测试验证确认和撤销只有一个赢家。 |
| 等食品候选时问热量，被当成选项输入 | 原流程优先消费候选回复。新流程把问答路由到现有只读工具并保留草稿。 | HTTP 测试对比问答前后草稿，随后仍能完成选择；超时和无效 JSON 也会保留草稿。 |

## 只读 MCP 复用

MCP 以独立 stdio 进程运行。客户端命令为 `java -jar /绝对路径/nutrilog-agent-1.1.0.jar --food-mcp-stdio`。可发现 `search_foods` 和 `calculate_nutrition` 两个工具。进程只访问本地目录和营养计算逻辑。NutriLog 可通过启动参数 `--nutrilog.food.mcp-jar=/绝对路径/nutrilog-agent-1.1.0.jar` 让问答工具走同一个 MCP 服务。

```sh
python3 scripts/verify_food_mcp.py backend/target/nutrilog-agent-1.1.0.jar
```

验证脚本分别用独立 Python 客户端和 NutriLog 工具适配器运行食品查询、营养计算、无匹配和非法重量。Maven 测试与 MCP 验证均由 GitHub Actions 工作流触发。

## 简历证据

- 可写：可恢复草稿、预览撤销、幂等确认、审计、故障测试，以及只读工具的双客户端验证。
- 重量提取实验：8 条真实 DeepSeek 重量样本，两种策略均正确 8 条，规则优先调用 2 次，逐条交给模型调用 8 次。这组数据仅衡量重量提取。
- 多轮对话实验：真实 DeepSeek 的 30 条保留对话通过数从 3 条提高到 30 条。阐明单食品场景、样本规模和通过口径。

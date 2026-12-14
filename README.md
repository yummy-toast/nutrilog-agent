# NutriLog Agent

NutriLog 是一个基于 Java 21、Spring Boot 和 Spring AI 的中文记餐 Agent。它通过规则优先、模型兜底提取重量，用 H2 保存澄清草稿及预览编号，并在用户确认后入账。

## 从这里开始

1. 打开 [实战学习计划](docs/agent-learning-plan.md)，从「回顾 A」的 VS Code 和 Java 21 环境检查开始。
2. 用 [课次进度表](docs/agent-learning-progress.md) 跟踪 3 次实现回顾和 8 次升级实战。
3. 第一阶段结合 [v1.0.0 功能基线](docs/reference/v1.0.0-baseline.md) 读源码。其中记录了自然语言记餐加入前的功能。

## 本地启动

需要JDK21及Maven3.9.9。Intel Mac可运行 `bash scripts/setup-macos.sh` 在 `.tools/` 内下载独立环境并运行测试，不替换系统Java。首次下载可能较慢。使用脚本安装的项目内 JDK 时，将下方 `JAVA_HOME` 设为 `$PWD/.tools/jdk/Contents/Home`。

在已安装 JDK 21 的 Mac 上，从项目根目录运行：

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$PWD/.tools/apache-maven-3.9.9/bin:$PATH"
mvn -Dmaven.repo.local="$PWD/.tools/m2" -f backend/pom.xml verify
java -jar backend/target/nutrilog-agent-1.1.0.jar --spring.profiles.active=demo-auth,local-db
```

打开 [演示页](http://127.0.0.1:8080/)。此启动命令启用演示账号和本地 H2，可运行下方的自然语言记餐演示。

同时提供官方Maven Wrapper（Maven3.9.9）：在JDK21可用时可用 `./backend/mvnw -f backend/pom.xml verify` 替代本机Maven命令。首次使用 Wrapper 可能需要下载 Maven。

## 自然语言记餐演示

1. 用教学账号 `alice` 和密码 `alice-demo-only` 登录，新建会话。保持食品下拉框和重量输入框为空。
2. 发送「帮我记今天午饭，米饭 200 克」。服务端列出生米和熟米饭并保存候选顺序。此时可停止服务，用原启动命令重开，再登录并选择同一会话。
3. 回复「2」选熟米饭。页面显示 200 克、260 千卡的待确认预览，日报尚无这条记录。刷新后在同一会话发送「查看预览」，可取回同一份预览。
4. 点击「确认记餐」。日报新增一条，确认超时后用同一操作编号查询或重试可核对已确认结果。

整条演示可离线运行。要验证重量兜底，设置 `DEEPSEEK_API_KEY` 并追加 `live` 启动配置，在新会话发送「帮我记今天午饭，熟米饭二百克」。

## 评测结果

- 离线 HTTP 轨迹断言覆盖规则命中、模型提取成功、模型超时后追问，以及确认后的状态查询。通过项目现有的 Maven CI 执行。
- 30 条真实 DeepSeek 保留对话上，旧版通过 3 条，升级版通过 30 条，覆盖口语、澄清、改口、取消、问答打断和重启。调用量、输入 token 和仍未通过的开发样本见[升级验证指南](docs/agent-v2-verification.md#2026-12-14-真实-deepseek-对照)。
- 同一批 8 条重量样本做真实 DeepSeek 对照。两种策略各正确处理 8 条，规则优先调用模型 2 次，逐条交给模型提取调用 8 次，平均每条由 1.00 次降至 0.25 次。样本覆盖阿拉伯数字、中文数字和缺重量输入，结果适用于这批重量样本。
- 重启后继续选择、刷新找回预览、确认响应丢失与并发确认的验证证据见[课次进度表](docs/agent-learning-progress.md)。

## 自然语言记餐升级

启用 `live` 配置后，Spring AI 会把当前消息和精简草稿转换成结构化动作，Java 负责食品匹配、校验和状态推进。可以按以下步骤演示：

1. 发送「今天的午饭记一下，米饭 150 克」，查看生米和熟米饭候选。
2. 回复「熟的」，查看 150 克待确认预览。
3. 发送「刚才说错了，改成 200 克」。旧预览被撤销，页面展示新预览。
4. 确认新预览。日报只增加一条 200 克餐食记录。可在步骤 1 后重启应用，重新登录并回原会话验证恢复。

启动方式、架构、前后对照和只读 MCP 的复用验证见 [升级验证指南](docs/agent-v2-verification.md)。默认离线启动仍可演示原有固定表达的记餐流程。

## 可选的 Compose 演示

在项目根目录运行 `docker compose up --build -d`，然后打开 [演示页](http://127.0.0.1:8080/)。
默认启用 `demo-auth,local-db`。H2 数据保存在命名卷，普通停止或重建容器后仍可使用。

需要体验真实对话时，在本地环境配置 `DEEPSEEK_API_KEY`，然后以
`NUTRILOG_PROFILES=demo-auth,local-db,live docker compose up --build -d` 启动。真实模型请求会产生费用。
演示步骤和评测范围见 [v1.0.0 验证指南](docs/release-1.0.0.md)。

## 真实模型冒烟

先完成打包，在本地终端设置 `DEEPSEEK_API_KEY` 后运行：

```sh
bash scripts/live-smoke.sh
```

脚本不会读取.env；示例配置只说明变量名。密钥不得提交Git或发送到聊天。真实请求会产生费用。冒烟脚本验证配置为 deepseek-chat、temperature=0、单次超时 30 秒、自动重试关闭，预期一次工具执行。聊天 HTTP 请求的模型、工具和总耗时限制见[执行预算](docs/reference/execution-budget.md)。

## 文档

[查看文档索引](docs/README.md)。

## 参考与复用说明

- https://github.com/leimuwife/Food_calories ：业务流程与工具调用设计参考。
- https://github.com/buxiangshuohua0724/nutrition-agent ：来源与缺失值设计参考。
- https://docs.spring.io/spring-ai/reference/getting-started.html ：兼容版本与集成。

当前Java业务代码独立编写，未复制参考项目代码或数据。Maven Wrapper由Apache官方插件生成，保留原许可证声明；项目整体尚未选定分发许可证。

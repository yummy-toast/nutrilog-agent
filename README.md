# NutriLog Agent

这个项目用于学习 Java Agent 链路工程。当前实战从现有的食品查询、工具调用、多轮会话和记餐事务出发，逐步实现中文自然语言记餐、多轮澄清、待确认任务恢复和轨迹评测。

## 从这里开始

1. 打开 [实战学习计划](docs/agent-learning-plan.md)，从「回顾 A」的 VS Code 和 Java 21 环境检查开始。
2. 用 [课次进度表](docs/agent-learning-progress.md) 跟踪 3 次实现回顾和 8 次升级实战。
3. 第一阶段结合 [v1.0.0 功能基线](docs/reference/v1.0.0-baseline.md) 读源码。当前的聊天记餐由用户在界面选择食品、填写重量，再预览和确认。

## 本地启动

需要JDK21及Maven3.9.9。Intel Mac可运行 `bash scripts/setup-macos.sh` 在 `.tools/` 内下载独立环境并运行测试，不替换系统Java。首次下载可能较慢。使用脚本安装的项目内 JDK 时，将下方 `JAVA_HOME` 设为 `$PWD/.tools/jdk/Contents/Home`。

在已安装 JDK 21 的 Mac 上，从项目根目录运行：

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export PATH="$JAVA_HOME/bin:$PWD/.tools/apache-maven-3.9.9/bin:$PATH"
mvn -Dmaven.repo.local="$PWD/.tools/m2" -f backend/pom.xml verify
java -jar backend/target/nutrilog-agent-1.0.0.jar --spring.profiles.active=demo-auth,local-db
```

打开 [演示页](http://127.0.0.1:8080/)。此启动命令启用演示账号和本地 H2，可离线体验登录、会话管理、食品搜索和日报。完整聊天记餐演示见 [验证指南的浏览器演示](docs/release-1.0.0.md#浏览器演示)。

同时提供官方Maven Wrapper（Maven3.9.9）：在JDK21可用时可用 `./backend/mvnw -f backend/pom.xml verify` 替代本机Maven命令。首次使用 Wrapper 可能需要下载 Maven。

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

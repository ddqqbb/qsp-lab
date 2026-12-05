# QSP Lab｜独立技术实验室

为 QSP 正式开发提前探路：找出真正的问题，尝试更好、更轻量的实现，以真实实验支持取舍。实验代码可全部废弃；没有值得反馈的问题也是正常结果。**不建立第二套开发手册、全量验收覆盖账本或永久实验任务库。**

正式项目 [ddqqbb/qsp](https://github.com/ddqqbb/qsp) 的 docs/replan 是只读设计来源。按任务固定 SHA 读取所需正式原文，不 fork、不复制手册、代码或历史，不写正式仓库。

## 每次云端实验

Human 与 ChatGPT 先定向选题，围绕一个功能点或具有共同核心问题的功能面，明确研究目标、阅读入口、范围与停点；授权后 ChatGPT 分配独立 exp/ 分支并登记 [在办实验](docs/RUNS.md)。Codex 定向读取相关正式合同，仅为实际依赖扩大阅读范围，在授权主题内自主探索、编码、运行、对照、制造反例。优先以最小真实实验检验核心假设，允许深入，不鼓励漫游。将本轮实际成果（可复现代码、测试、必要脱敏证据及简短 REPORT.md）全部交付到该实验分支，不写 main、不合并到 main。报告只提炼几个值得讨论的点；没有就如实说明。

Human 与 ChatGPT 讨论是否吸纳；正式工作线另行授权落实。完成决议并确认无依赖后，删除该实验分支和在办记录。main 只保存规则及当前在办清单。详见 [WORKFLOW](docs/WORKFLOW.md)。

## Codex Cloud 环境

只绑定本仓库。首次设置或必要重建时读取 [ENVIRONMENT](docs/ENVIRONMENT.md)，主动准备 Java 25 JDK、Maven、真实 PostgreSQL（原生优先）、Node.js LTS、Git，以及安全可用的 Docker/Testcontainers、Chromium 等工具，实际运行最小探针。没有 pom.xml/package.json 是有意的，不因此跳过准备。不安装 Redis 或无关服务。准备会话生成可审核 Install script、Start skill、草稿与测试报告；不自行发布、不写远端。已发布环境按需检查恢复，不重复完整安装及验证。

环境准入现为 PARTIAL_READY，核心工具据恢复报告可用；剩余边界见 WORKFLOW。Human 已取消最小域名白名单要求，但业务与 Git 安全边界不变。

## 规则入口

- [AGENTS](AGENTS.md)：执行权限与安全。
- [ENVIRONMENT](docs/ENVIRONMENT.md)：环境与资源。
- [DESIGN-SOURCE](docs/DESIGN-SOURCE.md)：只读来源及有效合同。
- [ROADMAP](docs/ROADMAP.md)：探路方向。
- [EXPERIMENTS](docs/EXPERIMENTS.md)：自主实验。
- [EVIDENCE](docs/EVIDENCE.md)：证据与精简反馈。
- [WORKFLOW](docs/WORKFLOW.md)：分支、记录、决议及清理。
- [RUNS](docs/RUNS.md)：仅当前在办实验。

仓库公开。仅用合成数据和任务独占本地假平台，禁止真实账户、真实凭据、私有 API（包括只读）、真实发撤单、测试网或资金划转。实验许可不是正式产品开发或 REAL 启用许可。

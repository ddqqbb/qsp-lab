# QSP Lab｜工程验证实验室

独立开展 QSP 预开发、工程验证及反例研究。目标是通过实际、可复现的工程证据提前发现设计问题，降低正式开发风险，比较更轻量可靠的实现。代码可以全部废弃；有证据的失败也是有效成果。

## Codex Cloud 首次设置：请先执行本节

**只选择本仓库 ddqqbb/qsp-lab，使用 main。** 首先阅读 [AGENTS](AGENTS.md)、[ENVIRONMENT](docs/ENVIRONMENT.md)、[DESIGN-SOURCE](docs/DESIGN-SOURCE.md) 与 [EVIDENCE](docs/EVIDENCE.md)。初始仓库只有规则文件，没有应用代码，这是刻意设计，不是项目缺失。不要因为没有 pom.xml 或 package.json 就结束自动设置；依据环境合同，在任务独占目录编写最小探针并实际测试。

准备 Java 25 JDK、Maven、真实 PostgreSQL（优先原生进程）、Node.js LTS、Git 及必要测试工具。真实验证编译构建、数据库事务、NUMERIC、正常重启、独立进程与锁竞争、固定设计 SHA 只读读取；安全条件允许时独立验证 Docker/Testcontainers、文件系统与 Playwright Chromium。不安装 Redis，不启动无关服务。

根据实际结果生成可重复的 Install script、Start skill、配置草稿与完整自检报告，注明真实版本、隔离措施、网络范围、测试失败及替代方案。**只准备环境，不开发产品、不写入 GitHub、不自行发布。** 发布后另以新任务核实恢复和必要依赖能力，不将准备会话的成功冒称新任务或正式工程验收通过。

## 阅读入口

| 文件 | 职责 |
| --- | --- |
| [AGENTS](AGENTS.md) | Codex 执行规则、授权和停止条件 |
| [ENVIRONMENT](docs/ENVIRONMENT.md) | 自动配置、安装、启动、准入测试 |
| [DESIGN-SOURCE](docs/DESIGN-SOURCE.md) | 正式设计只读来源、固定版本及有效合同 |
| [ROADMAP](docs/ROADMAP.md) | 实验目标、风险优先级及路线 |
| [EXPERIMENTS](docs/EXPERIMENTS.md) | 自主提取待验、任务及覆盖关系 |
| [EVIDENCE](docs/EVIDENCE.md) | 实证、复现、独立审核及反馈 |
| [WORKFLOW](docs/WORKFLOW.md) | 三方协作、并行、同步和当前停点 |

正式项目为 [ddqqbb/qsp](https://github.com/ddqqbb/qsp)，正式设计在 docs/replan。本仓库非其 fork，不导入其历史、手册、代码或旧实验成果。Codex 根据任务主动从公开来源读取固定 Git SHA 的必要原文，仅保存路径、原编号、SHA 和必要实验引用，不将正式手册复制到本仓库。

仓库公开，提交内容必须适宜公开。实验只使用独占合成数据和本地假平台，禁止真实账户、真实凭据、私有 API（包括只读）、真实交易、测试网、资金划转。任何实验授权都不是正式产品开发或 REAL 启用授权。

所有工程验证初始均未执行。任务必须获得明确授权，见 WORKFLOW。

# 正式设计来源与只读基线

本仓库不保存正式设计副本。业务合同的权威在独立公开仓库 ddqqbb/qsp；这里仅规定读取方式、版本及责任入口，不复制正文或旧实现。

## 1. 实际来源

| 入口 | 用途 |
| --- | --- |
| [ddqqbb/qsp](https://github.com/ddqqbb/qsp) / [docs/replan](https://github.com/ddqqbb/qsp/tree/docs/replan) | 持续推进的正式设计 |
| docs/V4.0/00-README.md | 正式协作、设计和阶段状态 |
| docs/V4.0/06-WORKFLOW.md | 最新停点、Human 决议及有效临时合同 |
| docs/V4.0/01-INDEX.md | 共同规范和模块导航 |
| docs/V4.0/02-SYSTEM.md | 技术栈、模块依赖、共同事务、安全及资源 |
| docs/V4.0/03-DATABASE.md | 数据身份、约束、事务 |
| docs/V4.0/04-DEVELOPMENT.md | 工程验收、V/X/B 责任与正式启用门槛 |
| docs/V4.0/05-PENDING.md（若仍存在） | 已确认决议、落实位置、剩余责任 |
| docs/V4.0/modules/、docs/V4.0/_draft/ | 正式与临时模块，按实际目录查找 |
| docs/V3.0/VERIFICATION.md、SYSTEM.md、modules/、contracts/ | V4 指定的已批准 V3，追溯未被替代责任 |

本次初始化只读核查 V4 SHA：8765517a3181b5fadc6baebd0bddbda960c8fcec。仅是编制观察记录，不锁定未来实验。当前正式 V4 指定 V3 已批准基线 d6932fe28e0678db858b5ad14aea20b545ca5d7e；每次核实际 WORKFLOW/README，如确有正式批准变更，记录准确依据。

## 2. 跨仓库公开只读

每项任务先取实际 docs/replan HEAD 并固定完整 SHA；指定历史版本时读取该准确对象。优先公开 raw 文件、GitHub 只读 API，不必克隆整个仓库。示例仅用于公开读取（不添加 Authorization、Cookie、PAT 等认证）：

```bash
git -c credential.helper= -c credential.interactive=never ls-remote --exit-code https://github.com/ddqqbb/qsp.git refs/heads/docs/replan
# 将实际唯一分支返回的 40 位 SHA 赋给 DESIGN_SHA
curl --fail --silent --show-error --location "https://raw.githubusercontent.com/ddqqbb/qsp/${DESIGN_SHA}/docs/V4.0/06-WORKFLOW.md"
curl --fail --silent --show-error --location "https://raw.githubusercontent.com/ddqqbb/qsp/${DESIGN_SHA}/docs/V4.0/01-INDEX.md"
```

若 Git 自动注入认证，改用无认证公开 HTTPS 请求。可从固定 SHA 的 commit/tree 接口枚举实际路径及读取 blob，truncated 时按子树补全。按实际链接、锚点读必要跨模块合同。临时原文在本任务独占的仓库外目录只读使用，按归属安全回收。不改 origin、不添加正式 qsp 为第二开发仓库/submodule/subtree，不向其写入，不 merge/cherry-pick、不复制开发手册或旧代码。仅保留 SHA、路径、原编号、必要简短引用和实验语义。

若网络阻断，报告实际失败，申请最小必要公开读取权限。不得用旧缓存、聊天摘要或最新 HEAD 替代指定对象；无关且安全的环境或纯技术测试可继续。

## 3. 判断有效合同

先核 WORKFLOW、README、PENDING 的实际确认和落实范围，再读正文、验收与相关共同合同。V4 已验收适用部分以正式正文为主；V3 未明确替代范围继续有效。Human 已确认的临时规则只在准确变更范围覆盖相冲突旧规则；PARTIALLY_INTEGRATED 已落实部分取正式正文，剩余部分取有效确认。已认可临时稿不是整阶段 HUMAN_PASS，DISCUSSING/CANDIDATE 和待认可稿不能自动替代批准规则。

特别核与本次问题相关的最新 Human 确认、适用临时稿及正式迁移状态；不能机械采用旧验收措辞或把历史未决当作仍未决。发现冲突报告实际位置和影响，原合同与候选验证分离，缺证不放宽保护。

## 4. 双基线及增量

任务记录实验基座/实际被测代码 SHA 或可取得完整差异、V4 SHA、必要 V3 原批准 SHA、源路径/锚点/原 ID、有效状态及适用范围。不得把动态分支名当固定版本，不无记录混用版本。

手册推进时不复制或合并入实验树，也不维护跨任务验收覆盖、镜像或增量任务库。仅在讨论吸纳或复用结论时核实际受影响源差异；改变不变量、接口、夹具、实现或环境导致证据不适用时定点复验。开放实验保必要失败和原证据。已取消行为按准确替代范围调整期望，保全部仍适用的原责任。反馈按 EVIDENCE 另获正式工作线授权，清理按 WORKFLOW。

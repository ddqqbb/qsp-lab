# LAB-09｜共同模拟执行与可信检查点

结论：在本实验的合成输入与缩减 owner 接缝内，一个共同纯内核、稳定原来源序、原事实/经济回执和少量可靠进度可同时支持 Backtest 可信续接及 Shadow 禁止补过去。未发现必须改变原实质业务合同的问题。两个主要错误组织——只信最大游标、只在门外判断而不在提交保护内重核——都产生了真实 PG 反例。建议保留原轻量方向；这不是正式工程验收，也不批准 P04 产品规则。

- 仓库/唯一分支：`ddqqbb/qsp-lab` / `exp/lab-09-simulation`。
- 实验基座：`824a4a34bc4ed1a25c754f98bdc7a9079186f2f3`。启动核得最新 main=`8fc87053a82004bcf743bb7559c98a6d1a26054c`，仅新增 LAB-09 登记；读取其规则，未合并进本分支。
- 正式 V4 固定为 [`f30ae560f110653802ce7927cdc7620a78d69955`](https://github.com/ddqqbb/qsp/tree/f30ae560f110653802ce7927cdc7620a78d69955)，V3 继承 SHA=`d6932fe28e0678db858b5ad14aea20b545ca5d7e`。P03 尚非 HUMAN_PASS，P04 未启动，原全部待验保持。
- 被测源码和独立预期逐文件固定在 [source-sha256.json](../../evidence/lab-09/source-sha256.json)，本提交保存其完整可取得内容。Git 交付只正常快进指定分支；实际远端 HEAD、REPORT 和关键文件的同步回读结果见本次交付回复，不能从本地报告存在推定远端已同步。
- 实测 Java Temurin 25.0.5.1+2、PostgreSQL 17.12、JDBC 42.7.8；4 CPU 配额、16 GiB 内存上限。原工具直接复用，无重新安装；新建任务独占 PGDATA/角色/库/loopback 端口，`fsync/synchronous_commit/full_page_writes=on`。见 [environment.txt](../../evidence/lab-09/environment.txt)。

## 1. 实际读过的合同及实现范围

主读 [SIMULATION TR-14～17](https://github.com/ddqqbb/qsp/blob/f30ae560f110653802ce7927cdc7620a78d69955/docs/V4.0/modules/trading/SIMULATION.md#tr-15)，尤其建单微秒/唯一首目标、观察分类、固定费用、共同顺序、实际 F、原责任恢复。因实际依赖，定向核了：

- [Market MK-16](https://github.com/ddqqbb/qsp/blob/f30ae560f110653802ce7927cdc7620a78d69955/docs/V4.0/modules/market/INPUT.md#mk-16) 与 MK-18：准确完成秒、零成交/新价分量、LIVE 发布序、历史固定截取和合法参考。
- [Strategy ST-46～49/51](https://github.com/ddqqbb/qsp/blob/f30ae560f110653802ce7927cdc7620a78d69955/docs/V4.0/modules/strategy/EVALUATION.md#st-47)：固定计划、轮初资金/对象、必要提交及恢复。
- [Portfolio PF-03](https://github.com/ddqqbb/qsp/blob/f30ae560f110653802ce7927cdc7620a78d69955/docs/V4.0/modules/portfolio/ECONOMICS.md#pf-03)、SYSTEM 协调/原操作恢复、DATABASE 的模拟单/观察/范围/Fill/fee/交付及进度，核原影响与回执必须和实际效果同事务。
- DEVELOPMENT 适用模拟/双时钟恢复验收、PENDING F03/F04/R05/R07/R10、README/WORKFLOW 当前有效状态及 P04 边界。未通读全手册、未复制正式原文；未读取或复跑 LAB-03～08 成果，亦未吸纳其结论。

[Kernel.java](Kernel.java) 是共用纯计算；[PgLab.java](PgLab.java) 是真实 JDBC/PG 缩减接缝，不是完整模块。订单与接纳映射合并承载，Fill 行带本模型唯一费用项，`delivery.pending` 代表本次同事务登记的准确经济影响，原经济回执和资本/share 更新同事务。它证明这些必要关系在真实 PG 可组织，不证明已经实现 PF-02/03 等生产公开 API、跨模块事务传播或完整资本分类。scope 行排他覆盖本夹具的共同资源；所有新 RC 回读在取得排他后另发语句。

固定模型为 LIMIT close 代理、全成或零成、成交价仍为原限价。一个行情内容行可被多笔原观察引用，但每订单/目标的结果和责任仍分别保留；没有逐秒任务、每单线程、第二经济账本、通用事件平台或永久逐轮 PREPARED。普通历史阶段由原事实派生，cursor 只在必要阶段可靠后前进。这个有界夹具不主张现有表数是生产最少表数。

## 2. 值得讨论的结果

### 2.1 原回执可支持落后检查点；历史结束不能吞掉未完运输责任

**原设计**：TR-17 §6 明定检查点可落后不可领先，观察、经济、正式轮、接纳可分别提交；DATABASE 范围进度不能领先原效果。TR-16 区分已应用和 ACK。

**实际证据**：在建单、观察事务前/后、经济应用后、ACK 后、正式轮前/后、新接纳前/后及进度前/后终止独立 JVM（注入退出码70），另一 JVM 回读真实 PG 再续接。完整集合全有或全无，已存在原 sim_id 不变，最终全部中间状态与手写 oracle 一致。见 [failure-stages.txt](../../evidence/lab-09/failure-stages.txt)、[execution.txt](../../evidence/lab-09/execution.txt)。

观察 T-MERGE 的真实协议故障另测了两个分支，不能用上述进程退出替代：

| 注入 | 独立协议证据 | 调用者 | 独立 PG 回读 |
| --- | --- | --- | --- |
| COMMIT 请求丢弃 | 看到 frontend COMMIT，未转发 | `08006`、结果未知 | 原观察/Fill/费用/待交均未成 |
| COMMIT 成功响应丢弃 | 已收到 backend `CommandComplete COMMIT`，未转发成功响应 | `08006`、结果未知 | 原观察/Fill/费用/待交完整存在，经济尚未应用 |

两者均在重新取得原排他、新 RC 核原结果后续接，原事实和经济没有重复。原始安全协议事件、注入命中、调用者结果和独立数据库正文同存 [commit-unknown.json](../../evidence/lab-09/commit-unknown.json)。只测本轮观察事务，没有重复完整通用经济事务实验，也没有声称所有事务窗口的提交未知已覆盖。

**反例/修正**：先把 cursor 提到18、再从它恢复，真实 PG 中没有任何观察却被跳过，见 [cursor-counterexample.txt](../../evidence/lab-09/cursor-counterexample.txt)。另一实现细节是先判断历史截止再扫描待交，会使截止后 ACK 无法续接；最终候选先处理原待交/ACK，再停止历史推进。已应用而 ACK 晚仍可固定合法轮输入；正常 PG 重启后补 ACK，不重放历史或经济，见 [ack-late.txt](../../evidence/lab-09/ack-late.txt)、[ack-recovered-after-cutoff.txt](../../evidence/lab-09/ack-recovered-after-cutoff.txt)。开发中发现与修正的测试标记竞态也保留于 [development-notes.txt](../../evidence/lab-09/development-notes.txt)。

**候选及代价**：复用原订单、观察、经济结果及有界扫描派生未完阶段；进度更新短事务最终复核，游标不是权威闭包。无需全流程长事务，但每次恢复须付出原结果/覆盖核查。这里只证明正常写路径不领先，不证明能自动检测任意静默数据库回退或损坏检查点。建议作为原合同实施方向，不新增产品决议。

### 2.2 Shadow 必须保真实过去边界，且旧代次和已闭范围要分别防守

**原设计**：TR-17 §4/6 的实际 F 可先于正式结果提交可靠保存；计算失败不能重新打开过去。仅增加 generation、查无、线程停止都不是封闭证明。

**实际证据**：一个独立 JVM 在门外实际算出旧目标可全成并保存 ready 标记后等待；另一连接在 scope 排他下可靠记录合成实际 F=17.200、封闭 `[16,17)` 并换代，随后释放旧 JVM。正常候选最终门内核原代次，拒旧路径；新代次重试同一过去目标又独立命中 `CLOSED_PAST`。故意去掉两个核验的候选则提交了 `G/16000000` 过去 Fill，见 [shadow-broken.txt](../../evidence/lab-09/shadow-broken.txt)。这不是只验证重启后新 worker 会跳过目标。

正常候选保每订单原缺口，再处理新合法 `[17,18)`；`auto_enabled=false` 仍可观察已核旧 GTC，实际事实 businessAt=18.180 而不是18.000或 ACK 时点。原缺口没有变成普通零成；失败轮未保存成功正式轮。见 [shadow-good.txt](../../evidence/lab-09/shadow-good.txt)。

**适用条件**：这个 F 是合成 owner 适配器交付的真实实验边界；前序不齐故该轮失败，不能用这个测试批准“先固定成功轮再处理旧观察”。PG 验证了范围/代次持久写与本实验正常观察写路径的门内复核，未验证真实 Market 发布、首次截取、机器钟回拨、进程重启资格或完整跨 owner 原子边界。原正式文字已经要求这些保护，不将反例包装成新设计漏洞。

**轻量候选及代价**：复用 scope/原控制可信头保存实际范围和依据，旧路径每次写/推进均复核；按需补原订单缺口，无逐秒栅栏平台。头可压缩范围但不可丢每订单观察或未知。新增写路径、回调、发布路径必须纳入同一保护，真实来源接缝仍是后续工程重点。

### 2.3 确定性须比较中间经济和固定轮输入，随机运行 ID 不能排业务序

**原设计**：TR-15/17 稳定原来源序、旧观察→必要经济→固定输入→正式提交→新接纳；固定后回款/新仓不能循环进入旧轮。

**独立预期**：初始现金1000、基础资产1、成本80；A 买 `.123@100`、费率5%、费用单位`.001`，费用`.007`、净`.116`；B 原卖 `1@100`、USDT费用5。目标 close=100，按固定来源 A→B。随后原轮接纳 C 买 `1@100`，下一秒 close=99 仍按100成交、费用`.05`。

| 可靠位置 | cash | base | cost | capacity |
| --- | ---: | ---: | ---: | ---: |
| A 已应用 | 987.70 | 1.116 | 92.30 | 2 |
| B 已应用/17秒轮输入 | 1082.70 | .116 | 12.30 | 1 |
| C 接纳 | 1082.70 | .116 | 12.30 | 2 |
| C 已应用 | 982.70 | 1.066 | 112.30 | 2 |

手写 [backtest.expected](../../fixtures/lab-09/backtest.expected) 同时核原订单/观察/Fill根、费用、业务时刻、各经济回执、成本、firstFill、容量、预占、轮输入对象及待交状态；不是实现自己计算 expected。实际 [baseline.txt](../../evidence/lab-09/baseline.txt) 中原轮对象仅A，后续C没有加入旧轮。三独立 JVM、固定随机种子909、不同分批/发起延迟及随机 sim_id 下轨迹一致；另用 `pg_stat_activity.wait_event_type='Lock'` 独立观测实际等待，不能只凭 sleep 称并发。

区分性反例：原轮资金1082.70、预算1200，事务内把当前资金假设为1582.70，读原轮仍拒，错误读当前值会放行。该扰动随后回滚；[round-budget-counterexample.txt](../../evidence/lab-09/round-budget-counterexample.txt) 只证明资格谓词/固定查询，不冒称完成一次真实 PF 后到回款。

PG 还核了 IOC 价格不符后的无Fill责任闭包、GTC连续两秒不符仍保原单/占用且不造经济待交、缺完成证据时保原位置/责任，以及读未来目标正文前拒绝。见 [no-fill-and-unresolved.txt](../../evidence/lab-09/no-fill-and-unresolved.txt)。准确 `NO_TRADE`、无价独立零成交、未完成、迟到/核验序、IOC目标、GTC未证前序、同边界取消规则及精确费用边界另有纯算法正负例，见 [kernel.txt](../../evidence/lab-09/kernel.txt)。不把这些全部算成 PG 验证。

**建议及代价**：复用原来源祖先身份和固定比较规则；本夹具使用稳定来源文本的 `COLLATE "C"`，随机 sim_id 仅关联。稳定序、原完整旧单集合和中间回执是成本，不能用只比较最终余额或只存最大秒规避。未测排序性能、生产容量或大数据吞吐，不建议引入新的排序账/调度平台。

## 3. 证据边界及未验

[summary.json](../../evidence/lab-09/summary.json) 是最终实跑状态，运行命令退出0；错误候选被检测记为反例成功，不能称错误实现通过。全部输入为合成，公开正式设计匿名只读，实验执行无真实交易所客户端、私有读、发送/取消、密钥或测试网调用；未构造假“真实能力通过”计数。

- 纯算法：双时钟/目标、行情分类、同边界规则、费用；合成 owner 证据不是生产授权证明。
- 真实 PG：原子集合、原身份、精确数值、中间回执、落后进度、无Fill分支、范围保护、ACK；源完成/覆盖/发布由合成适配器提供，未实现真实 MK-16。正文源查询界限只在本适配器证明。
- 实际并发/故障：独立 JVM、真实行锁等待、客户端 `Runtime.halt`、两类实际 COMMIT 协议丢失。实际正常 PG stop/start 另列，不是数据库崩溃、断电、备机/故障转移。
- 正式轮为缩减固定输入/提交事务，无完整指标/H、ST-47到ST-49准备期间竞争；同边界取消/控制只有算法证据，未实现全部PG控制事务。
- 固定事实修订1；未验费用后继更正、旧 ACK 对新修订、完整成本分配/尾量、PF全部经济分量、完整跨owner锁序、任意旧路径集合、未知保护本身COMMIT未知组合。
- 未验真实时钟、线上接收序、全部身份兼容、生产公共来源/资格、历史槽释放、Shadow本人恢复/人工确认实现、P04结束/异常四条件/删除、长期负载和灾后静默回退。

本次没有需要 Human 立即改变实质合同的候选。后续若采用本组织，真实来源/首次固定边界、生产所有写路径覆盖及完整 owner 原子集合仍须独立工程验证。全部原正式待验保持，不关闭任何原责任。

## 4. 复现与安全资源

工具路径可通过 `LAB09_JAVA_HOME`、`LAB09_PG_ROOT`（含 `lib/postgresql/17/bin` 和 `share/postgresql/17`）、`LAB09_JDBC_JAR` 覆盖；默认是本环境已发布工具。无 Maven/额外服务需求。

```bash
# 从实验仓库根目录，源码编译至新独占 /tmp 目录，不写仓库构建缓存。
python3 experiments/lab-09/verify.py --out /tmp/lab09-reproduction-evidence
```

脚本创建全新 PG 实例/合成角色与库，断言 Java25；执行后只停止该实例，保留可审查临时数据，不触碰未知服务。随机生成的本地密码仅在运行目录0700下私有文件，未写证据；代理只绑定127.0.0.1，证据只记录协议标签与明确COMMIT事件，不记录认证或SQL正文。重新运行必须生成新实例，不清理或覆盖旧成果。

需要定点观察可用 `bash experiments/lab-09/run.sh {check|start|stop|compile} RUN` 和 `... java RUN PgLab snapshot SCOPE`；动作前核运行目录所有者、标记、PID及准确PGDATA。`verify.py` 中列出完整实际命令、固定故障点与oracle。最终源码摘要与安全实值一并保存，正式手册副本、PGDATA、依赖jar、编译产物和临时口令均不交付。

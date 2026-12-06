# LAB-07｜N2 持久经济应用与提交未知恢复

**真实 PostgreSQL 上，这个有限 N2 事务闭包及提交未知恢复路径成立。** 同库原子提交、准确原键和必要行锁已足够承担本轮应用防重；查无后还需可靠封闭尚未入事务的旧执行路径。未发现原合同必然缺陷，发现了两个不能省略的实现细节：持锁查无不自动封闭旧 worker；一条 SQL 内等待锁不会刷新该语句的快照。

实验仓库 `ddqqbb/qsp-lab`，分支 `exp/lab-07-economic-transaction`；起点 `ee1d572130d9f4173636231981f49ec66de2a64b`。启动时核实际远端、工作区并新建独立工作树；最新 main 规则取 `18492ab7d0dfc252d05ff295b31dca3490716f3c`，没有合入后续登记。正式设计固定 [44493454ce979161f615a05aed1bda91755eb9e1](https://github.com/ddqqbb/qsp/tree/44493454ce979161f615a05aed1bda91755eb9e1)：定点读取 [PF-03](https://github.com/ddqqbb/qsp/blob/44493454ce979161f615a05aed1bda91755eb9e1/docs/V4.0/_draft/portfolio/ECONOMICS.md#pf-03)、PF-01/02 必要身份及影响、[TR-04](https://github.com/ddqqbb/qsp/blob/44493454ce979161f615a05aed1bda91755eb9e1/docs/V4.0/_draft/trading/FACTS.md#tr-04)、TR-03 交接、[operation-recovery](https://github.com/ddqqbb/qsp/blob/44493454ce979161f615a05aed1bda91755eb9e1/docs/V4.0/02-SYSTEM.md#operation-recovery) 及 [transactions](https://github.com/ddqqbb/qsp/blob/44493454ce979161f615a05aed1bda91755eb9e1/docs/V4.0/03-DATABASE.md#transactions)。按 DESIGN-SOURCE 定点核 00-README/06-WORKFLOW/05-PENDING，J01-3 及联合收口已获认可，原工程待验不因本实验关闭。

被测源码、SQL、独立夹具、脚本的精确散列在 [tested-files.sha256](../../evidence/lab-07/final/tested-files.sha256)，与本报告同提交可取得。实际远端提交及回读核对在交付回复提供。

## 1. 提交成功而响应丢失，已与普通回滚严格分开

Java 25、JDBC 42.7.8、原生 PG 17.12，`fsync=on`、`synchronous_commit=on`。只连接本任务新建的 loopback 实例，代理理解 PG v3 完整帧；认证载荷透明转发、不写日志。原子写完后由实际 JDBC `commit()` 发出 COMMIT；没有用“COMMIT 返回后应用层抛异常”冒充提交未知。

| 注入点 | 实际协议命中 | 调用方知识与独立数据库观察 |
| --- | --- | --- |
| 后端 C(COMMIT) 已到代理，尚未转发 | COMMIT 请求12字节已转发；后端 COMMIT 标签1个；COMMIT 响应转发0字节 | JDBC `08006`，调用方 RESULT_UNKNOWN；直连已见完整回执及 +1100，原键恢复 FOUND，重复交付资产差额0。 |
| COMMIT 请求转发前断连 | 前端 COMMIT 1个；转发0字节；后端 COMMIT 标签0个 | 同样 JDBC `08006`；另证旧 backend 已退出，再经原排他/资源保护查无及封闭，才得 ABSENT_FENCED；原键续办一次 +1100。 |
| 四个写点客户端注入 SQLException 后显式回滚 | 精确 `P0002/INJECTED:<stage>`，由 Java 抛出 | 这是普通事务回滚对照，不是 PG 服务端错误或提交未知。目标、已应用、投影、回执之后分别中断，9表完整小闭包回到旧值；已持久的来源事实及原责任仍在。 |

见 [最终实际日志](../../evidence/lab-07/final/run.tsv) 中 `WIRE_COUNTERS`、`BACKEND_GONE`、`FAULT_RECOVERED`、`INJECTED_ROLLBACK`。所有故障均限于自己的连接/代理，没有重启未知宿主服务。代理只支持本轮无 TLS 的顺序 simple-query 连接，不是通用网络故障平台。

## 2. 最小可靠组织：已有原身份记录、行锁、锁内代次核验

本轮候选将逻辑原操作保存在一行中：唯一 `op_id`、不可变准确内容、`epoch`。注册可靠提交后才把该 epoch 固定交给 worker。每次应用严格遵同一顺序：原操作行 → scope → 合成 A 来源 → T 事实 → P 资本 → 原根；**取得原操作行锁后**核 worker 的 epoch，再取必要资源，另发新 RC SQL 查完整回执。所有写入口都遵守此协议，且效果与回执同一事务。

恢复沿原键取得相同保护，等旧事务结束，另发 RC 查询：有完整结果便复用；没有则在持锁时持久增加 epoch，可靠提交后才能宣布旧 epoch 未生效并让原键以新 epoch 续办。封闭本身不应用经济、不清责任。锁不可得仍 UNKNOWN。两处实际 `55P03` 和 P_CAPITAL 不可得对照均保住原责任，没有取得后序资源就没有提前推进 epoch。

最小反例已实际跑出：一个旧 JVM 停在事务外，恢复者取齐同序行锁、读空并提交，但**省略 epoch 变化**；恢复者离开后，旧 JVM 仍成功写入 +1100。正确候选同样调度下旧 JVM 得 `P0003/FENCED_OLD_EPOCH`，资产0；随后仅原操作以新 epoch 合法续办。另有已在事务内的旧 JVM：独立连接从 `pg_stat_activity/pg_blocking_pids` 证实恢复者等待其 `transactionid`，旧者提交得到 FOUND，旧者回滚得到 ABSENT_FENCED。协调依靠实际服务器等待关系和进程管道，不凭 sleep 推断。见日志 `PG_WAIT`、`LATE_FENCE`、`UNSAFE_ABSENCE_REFUTED`。

代价是原操作记录须预先存在并保留；不存在的行不能靠 `SELECT FOR UPDATE` 保护逻辑键。本夹具注册、T-ECON、ACK 分别提交；产品若已有原持久交付/应用记录，应优先复用其身份和封闭字段，不新增通用操作账本、消息代理或租约系统。实验拆表是为观察各原子成员，并非建议采用该物理表数。无 fence 的原子唯一回执仍可能防重复增量，但不能支持“以后再无旧效果”的查无结论，两者不能混同。

### 一个真实的 RC 语句快照陷阱

`CteSnapshotProbe` 用三个独立 PG 连接复现：A 持 gate 行锁并插入未提交回执；B 在一条 MATERIALIZED CTE 中先取锁再数回执；C 证实 B 正被 A 阻塞，才允许 A 提交。B 的**同一 SQL 数到0，下一条 RC SQL 数到1**。所以不能仅为省一次往返，把等待原事务与新视图查回合并为同一普通 SQL。当前候选分成两条语句，没有该问题。这是错误 SQL 组织反例，正式合同已经要求新 RC 视图，并非新发现的规则漏洞。

## 3. 经济差额和 ACK 各自持久，责任按准确范围保留

[独立手工预期](../../fixtures/lab-07/expected.tsv) 依据原 gross1100、现金/经济成本1000、USDT费未知→10→5，其他费已证0。实际持久资产差额为 **+1100 / −10 / +5**，最后1095；重复、可证祖先效果0。分类从待分类1100，变为本金1000/盈利90，再到盈利95；成本分量没有重复结转。数据用无 typmod 的 NUMERIC 与 BigDecimal，无 double、epsilon 或显示舍入。

已应用费10被质疑而无新值时，保留 fee10、资产1090及旧应用历史，当前分类目标与可信掩码失效，不撤成费0。修订前后关系来自合成持久事实的明确 parent/proof，不按最大号或到达顺序决定。两个 JVM 的 r3/r2 竞争中 r3先提交，迟到 r2 被证为祖先、效果0；同值新 r4 仍保存新依赖。未证分支拒绝，原待交保留；同一 op 换成另一个合法事实，准确命中 `OP_IMMUTABLE_CONTENT_CONFLICT`。

准确 PENDING_EVIDENCE 回执可以结束运输，但必须已有全部本夹具接收范围及 P 未解责任。ACK 独立锁原 delivery、核 consumed/receipt/impact 的确切来源、目标及分量范围。ACK 的 COMMIT 响应也真实丢失；按原 delivery 查回成功，重复旧 ACK 不改变任何经济值，不清 r2、其他根或未解费。删除 consumed 的未提交反例被拒并回滚，证明只有回执 ID 不够。ACK 缺结果不据此声明未生效；本轮实际验证的是已提交 ACK 查回和准确幂等重送，没有验证所有 ACK 故障窗口。

`audit_state.classification_trusted` 只表示已应用目标的本地分类证明，不是资格许可；新 `pending_impact`、新分支或源头变化仍须纳入真实动作保护。旧影响行及历史应用不因运输 ACK 删除，本轮没有实现完整许可系统或订单责任释放。

## 实际交付、复现与限制

最终运行 Java 检查全部通过（含270条主探针断言，另有 CTE 断言），主 Java 约8.144秒，包含多次建连及子 JVM 启动，**不是生产吞吐指标**。独立 `psql` 导出375行实际状态；只对本任务实例正常 stop/start 后，第二次独立回读逐字相同，SHA-256 `219bafcef1386756877904de3e7eab8e43dc01fdfde89f72306ec0d0657f5da5`。见 [数据库回读](../../evidence/lab-07/final/db-readback.tsv)、[退出码](../../evidence/lab-07/final/exits.tsv)、[PG配置](../../evidence/lab-07/final/pg-settings.tsv)。这是正常重启持久性证据，不是断电、存储损坏或主从切换验收。

资源：cgroup4CPU/16GiB；PG shared_buffers32MiB、20连接，主 JVM256MiB、子 JVM96MiB，整体150秒上限。复用现有工具，无下载/安装、无容器、无外部平台访问。独占随机端口、数据/socket及临时合成认证均已安全回收；不交付 PGDATA、认证配置、构建缓存。首次集成曾在 Java 成功之后因执行中的脚本被并行改写而退出2，未做后续 psql 回读；保留 [失败记录](../../evidence/lab-07/development-01/FAILURE.md)，固定文件后才执行本次最终验证，未将该次记为整轮通过。

在仓库根目录使用现有 JDK25、PG17 和 JDBC42.7.8：

```bash
LAB_JAVA_HOME=/path/to/jdk-25 \
LAB_PG_BIN=/path/to/postgresql/bin \
LAB_PG_SHARE=/path/to/postgresql/share \
LAB_JDBC_JAR=/path/to/postgresql-42.7.8.jar \
bash experiments/lab-07/run.sh /tmp/lab07-reproduced
```

输出目录必须不存在；脚本新建并回收自己的实例，编译、故障/并发验证、独立 SQL 回读、正常重启复核均实际执行。环境默认路径可直接用于本云工作区。不要在已有业务数据库上手工执行实验 SQL。

未验范围：真实来源可靠性、全量 Portfolio/成本/NAV闭包、完整跨 owner API和 REAL_WRITE_INTERLOCK；所有生产 worker 入口都受 fence 约束的工程证明；注册/恢复自身 COMMIT 响应丢失、ACK 未提交及迟到封闭的全部组合；数据库故障转移、断电、WAL损坏、生产连接池/TLS/流水线、长时负载及清理防重保留政策。本轮只有候选入口内的有限闭包和已列故障可判通过，不替代正式工程验收。核心问题已有可信证据，停止扩展及下一实验。

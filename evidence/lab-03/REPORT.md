# LAB-03｜唯一发送与 H 交接原语

结论：**轻量实现值得保留，但当前证据不足以认定原 H 合同已可直接落地。** 最有价值的结果是一个实际 POST 重送反例、一个 JDK 组合配置候选，以及一个严格时间边界反例。没有为了获得 PASS 扩展成交易系统。

## 三项技术结论

### 1. 一次 API 调用不保证一次外发；默认 HttpURLConnection 应排除

本地假平台完整读完 POST 后丢弃响应，默认缓冲 `HttpURLConnection` 在 EOF、RST、复用连接上的响应丢失及 307 四种情形都出现 **1 次写 API 调用、2 个完整相同请求**。第二次由客户端隐藏行为发起，不是测试代码重试。夹具另有显式两次应用调用的负控，证明计数器确实能检出重复。

Java 25 `HttpClient` 默认 POST/DELETE 在这些完整请求后断开的用例中只出现 1 个完整请求，但首次连接刚 accept 就 RST 的一次实测出现 **2 个连接、1 个完整请求**。这不能当作原“唯一一次传输尝试”已经通过。单独 `disableRetryConnect=true` 也不覆盖所有行为：GET 故障对照与配置 authenticator 的 POST 401 对照仍重送。GET 仅用于揭露客户端行为，不是交易写候选。

值得保留的轻量配置是：

```text
-Djdk.httpclient.disableRetryConnect=true
-Djdk.httpclient.redirects.retrylimit=1
-Djdk.httpclient.enableAllMethodRetry=false
```

同时显式 `HTTP_1_1`、`Redirect.NEVER`、无 authenticator、直接连接、固定请求和无外层重试。上述属性必须在 JVM 启动时设置；不能在客户端已经初始化后改属性来做可靠对照。

名称容易误导：`redirects.retrylimit` 控制的其实是 redirect 或失败后的总尝试次数。固定 JDK 源码 `MultiExchange.responseAsyncImpl` 在第二个 exchange 前检查上限；`PlainHttpConnection` 内部另有连接重试，受 `disableRetryConnect` 控制，所以两个开关各有作用。源码路径、定位和内容哈希已保存于 [jdk-source.json](run-20261206T095318Z/jdk-source.json)。

**本次组合配置下，所有 JDK 测量项的连接数和完整请求数均 ≤1**，包括认证和 GET 故障对照。这是固定发行版、直接本地 HTTP/1.1 路径的实证与源码支持，不是 TLS、代理、HTTP/2 或所有未来 JDK 的保证。属性是 JVM 级别，还会影响同进程合法读取；读取重试应由各自受预算约束的调用明确管理。

### 2. 最轻 H 候选是私有 adapter 接受后，由原调用继续发送；sendAsync 不能直接充当 H

候选代码在门外固定目标和私有请求字节；门内消费原调用绑定的 Permit、核控制/预算/期限、接受固定尝试；**adapter 自己释放门后，原线程在同一调用栈继续一次 Socket 尝试**。没有任务队列、第二个 worker、可再次领取的任务或返回给业务方的发送句柄。

受控闩锁实测了两种顺序：控制先成立，H 和请求均为 0；H 先成立，再暂停到尚未调用 Socket 时让控制关闭，随后原固定请求仍只发送一次。H 后真实连接拒绝仍记 MAY_HAVE_BEEN_SENT，不退预算；重复调用只拒绝本次调用，不能反推原请求未交接。这支持进程内顺序和一次消费，**不证明 Claim、跨 JVM 或完整发送知识持久化**。

这里的 H 是“传输 adapter 已不可撤回地承担这一次固定尝试及未知责任”，不保证字节一定到达。代码中的接受计数只用于观测；不能仅凭计数器或 CAS 把原合同的 H 宣告实现。

三个异步边界实验说明为什么不能直接把 `sendAsync` 返回当作 H：

- 固定 executor 暂停时，`sendAsync` 已返回，但 BodyPublisher 订阅和假平台请求都为 0；在释放 executor 前 cancel，最终仍是 0。取消结果不能泛化为其他时点的未发送证明。
- 自定义 BodyPublisher 在返回后仍可改变最终正文；不可变 `HttpRequest` 并不自动冻结任意 publisher。该负控不表示标准不可变字节用法有同样缺陷。
- `Executor.execute` 会同步进入调用线程；受控 executor 阻塞时，共同门仍被占有、控制不能取得门。因此异步 API 名称不能证明门内无等待或有硬时限。这不声称默认 executor 在本实验发生了网络阻塞。

可以把受约束的 JDK 客户端放在 adapter 的门外传输部分继续评估。**本实验分别验证了原始 Socket adapter 和 JDK 配置，没有把二者集成后冒称完整纵向通过。**

### 3. “最后时间检查，然后另一个物理 H”不能严格封住期限

H06 用 latch 钉住最后一次 `nanoTime()` 检查通过之后、接受之前；控制线程等待真实单调 deadline 越过才放行。最终 **H 在期限后接受，平台收到 1 个请求**。锁阻止其他受门约束的发布，却不阻止时间前进。再次读时间只是产生新的检查至接受间隙，不能用预计签名耗时或增加压力测试轮数证明严格期限。

这否定当前被测的 `checkTime(); ...; laterH();` 形态，**不证明所有 H 定义不可能**。可提出一个需要明确语义的替代：私有 `acceptIfValid(fixedAttempt)` 把成功路径最终时间读取作为整个条件接受的线性化点，从该点起固定尝试不可撤回；随后异常全部按 H 后处理，不退款、不重签、不重领。预算、控制与上下文必须共同受保护，且不能把普通预检查返回值改名为 H。此替代仅做语义分析，未实现或判 PASS。

若要求 H 必须是随后独立发生的客户端接受或 socket 写，而还要求这件事发生时严格未到期，则在允许任意 JVM 暂停的条件下，本实验已给出候选反例。门内 CPU 工作也没有硬实时墙钟上限；加入预启动线程或虚拟线程不会消除此问题。

## 候选对照

| 候选 | 可靠性证据 / 判断 | 复杂度与限制 |
| --- | --- | --- |
| 默认缓冲 HttpURLConnection | FAIL：实际完整 POST 重送 | API 最少，但不合唯一发送 |
| 固定长度 streaming + 禁 redirect | 本组完整请求≤1 | 未证明所有底层重连；没有所需 H 原语，不作首选 |
| JDK HttpClient + 组合配置 | PARTIAL：所测 JDK 项连接/请求≤1，源码支持 | 复用协议栈最轻；JVM 全局配置，升级需复验，H 另行实现 |
| 原调用私有 adapter + raw Socket | PARTIAL：一次消费与控制顺序成立；严格时间 FAIL | 本地代码易审计；生产 TLS/解析/资源上限工作量大，不能直接采用 raw 代码 |
| 门内 sendAsync | 不能据返回/Future证明 H；已给出可控反例 | 客户端调度、正文生命周期、取消和同步回调增加证明负担 |
| 预启动停驻 worker | STATIC：能做一次消费，但原合同不交另一个 worker | 多一次所有权交接，还需阻止释放门前联网；因明显合同偏离未编码扩展 |

建议保留“原调用私有 adapter + 受限 JDK 客户端”作为下一步最小候选，并先明确时间线性化含义。此建议不删除四层防线、不修改正式合同，也不把本地实验变成真实启用资格。

## 复现与实际证据

- 任务 / 执行：LAB-03；Codex 主代理与两个实现子代理；2026-12-06 UTC。
- 正式基线：[EXECUTION.md#n1-boundary](https://github.com/ddqqbb/qsp/blob/46259424145700bb5bbab902073f0c6bcc083ea9/docs/V4.0/_draft/trading/EXECUTION.md#n1-boundary)，完整 SHA `46259424145700bb5bbab902073f0c6bcc083ea9`，blob `3e91f9d92cbefb6f3a8e36d89a270d2e9524a84f`。同 SHA WORKFLOW/README/PENDING 定向核读，J06-3/J06整体已认可、工程待验保持；未采用动态 HEAD。
- 实验基座 `b2ab31a5a8a035557f3e80886924581043afb589`；本地分支 `exp/lab-03-unique-handoff`。只有 `experiments/lab-03`、`evidence/lab-03` 新文件；被测内容由 [tested-files.sha256](run-20261206T095318Z/tested-files.sha256) 与随附完整源码确定，不把基座 SHA 当作被测实现 SHA。
- 运行 `run-20261206T095318Z`；Linux x86_64，Temurin **25.0.5.1+2-LTS**，cgroup 4 CPU 配额、16 GiB 内存；每个实验 JVM `-Xmx256m`。无外部 Java 依赖、无 PG 或 Docker。
- 3 × 52 个传输用例执行，8 个 H oracle，4 个异步观测断言。编译和 5 次 JVM 命令均退出 0。H06/H08 以及重送、可变正文等故意反例保留；套件成功表示反例被检出，不表示方案全通过。
- [完整命令](run-20261206T095318Z/commands.txt)、[退出码](run-20261206T095318Z/exits.tsv)、[版本](run-20261206T095318Z/java-version.txt)、[默认传输](run-20261206T095318Z/transport-default.log)、[仅关连接重试](run-20261206T095318Z/transport-disable-connect.log)、[组合配置](run-20261206T095318Z/transport-hardened.log)、[H](run-20261206T095318Z/handoff.log)、[异步边界](run-20261206T095318Z/async-boundary.log)。
- 实际入口及命令见 [README](../../experiments/lab-03/README.md)；运行 `LAB_JAVA_HOME=/path/to/jdk-25 ./experiments/lab-03/run.sh` 即可复现。timeout 有界；所有夹具使用本次创建的 loopback 临时端口和自有线程，进程结束回收资源。

假平台独立读完整 Content-Length 正文并校验固定字节后计 `fullRequests`，另计接受连接与故障注入；不以客户端返回值当外发计数。复用用例的预热 GET 不计写请求，连接数包含预热；测试的是“复用连接完整收到写请求后断开”，不冒称全部 stale-pool 时序。读前 RST 存在内核时序差异，完整请求为 0 不证明没有字节写出。TCP 正常重传不是本实验计量的应用重送。

测试没有随机采样，竞争用闩锁构造确定顺序；64 个非 owner 线程仅攻击一个进程内 Permit，不能冒称多 JVM。开发中修正过一次编译名遮蔽和重复 Permit 误报原请求未交接的问题，后者增加断言并在最终运行及复核中重跑；最终完整源码与结果一致。子实验细节见 [transport-notes](transport-notes.md)、[handoff-notes](handoff-notes.md)；独立子代理阅读与复跑范围见 [review](review.md)。

## 合同覆盖与停止

| 定位 | 本实验对应 | 状态与边界 |
| --- | --- | --- |
| TR-08-T09/10 | 私有 owner/context 绑定、一次 CAS、错误调用与重复调用 | PARTIAL；无 Claim 签发、全部身份字段或序列化攻击证明 |
| TR-08-T11/14/15 | 原调用连续门、H与控制两种顺序、故意提前解锁反例、异步边界 | PARTIAL；无跨 owner DB 发布保护和锁全序 |
| TR-08-T13/22；TR-09-T06 | 最后有效时间读后暂停至过期 | FAIL：被测分离检查/实际接受形态；未否定所有线性化定义 |
| TR-09-T07/08 | 客户端重送、redirect/auth、连接及响应故障 | 原默认客户端 FAIL；受限 JDK 路径 PARTIAL；代理未测 |
| TR-09-T11/12 | H后占用不退、真实连接拒绝仍未知 | PARTIAL；仅单进程合成预算，无真实共享来源窗口 |
| 持久 Claim、COMMIT 未知、OS终生锁、跨 JVM、数据库恢复、T-RECEIPT | 按研究范围保留缺口 | NOT_EXECUTED；没有 Mock 伪装为真实数据库证据 |

证据类别为 STATIC、UNIT/受控并发、FAULT、PUBLIC_SPEC/SYNTHETIC_SOURCE；不是 DB_REAL、MULTI_PROCESS、真实平台或目标部署验证。N3、资金经济、前端、完整交易系统均未开展。TLS、DNS多地址、HTTP/2、代理/网关和真实签名时钟留未验，不向真实交易平台发起任何实验。

环境报告出站网络为 unrestricted；本任务没有修改网络权限，实验目标由代码固定为 loopback，外部读取仅用于指定 GitHub 公开设计。不能把这称为网络层严格隔离。未推送、未开 PR、未修改正式仓库；交付本地源码、证据及可下载归档，由后续获准维护决定同步。

**停止条件已满足**：核心问题已有实际重送、源码解释和确定性时间反例，能区分候选成本与限制。剩余语义取舍与生产链路验证不能靠本实验继续堆用例自动解决，故在这里结束；整体 N1 工程待验状态不变。

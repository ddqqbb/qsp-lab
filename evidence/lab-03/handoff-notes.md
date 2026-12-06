# LAB-03 H 交接候选实测备注

源码：`experiments/lab-03/src/HandoffProbe.java`。本文件是子任务作者自检，不是独立复验、正式设计批准或 N1 全体验收。

基线为 `ddqqbb/qsp@46259424145700bb5bbab902073f0c6bcc083ea9` 的 `docs/V4.0/_draft/trading/EXECUTION.md`，TR-08 §2～5、TR-09 §1～3。实验仓库基座 `b2ab31a5a8a035557f3e80886924581043afb589`；当前被测代码以随附源码及总报告校验和为准。只访问本任务 JVM 创建的 loopback HTTP 假平台及本任务占用但未监听的 loopback TCP 端口。

## 候选是什么

门外固定不可变目标和完整请求字节。私有 Permit 绑定原调用线程及 Prepared 对象，一次 CAS 后任何失败都终止该对象。唯一 adapter 持共同门消费 Permit、核控制/期限/预算、扣一次预算并接受固定尝试；在 adapter 内释放门，然后仍在原线程、原调用栈执行一个 Socket 连接及一次 HTTP 请求，没有业务任务队列、执行器选择、Future、可取消句柄、重建请求或重送分支。连接与响应各有 1 秒超时，假平台响应固定且很小。

该候选的 H 是 **adapter 接受固定尝试的责任边界**。它不是 Permit CAS，也不是 socket 首字节或保证送达。H 后捕获的 I/O 失败返回 MAY_HAVE_BEEN_SENT，预算不退款；本次没有验证任意中断、Error 或进程退出后的结果交付。代码中 `accepted.incrementAndGet()` 表示这份私有接受动作，后面的时钟读只是接受后的观测。此定义只有在认可“固定同调用直接 continuation 可作为实际传输接受”时才成立；不能用实验中的计数器本身证明原合同已经满足。没有在原调用外提供新的执行资格。

这里的 Permit 由测试 enclosing class 直接创建，**没有 Claim COMMIT 事实**，不声称实现了持久唯一性、COMMIT 未知、跨 JVM 防重、OS 排他或完整凭据绑定。64 线程用例只攻击同一个进程内对象，不冒称两个 JVM 或数据库竞争。

Permit 消费失败只拒绝本次调用，结果保守返回 MAY_HAVE_BEEN_SENT，不把重复调用未进入 H 当作原请求未交接；H01 专门断言第二次结果不可降为 NOT_HANDED_OFF_PROVEN。后者仅在本夹具首次成功消费 Permit 后、唯一同步路径已明确在 H 前终止时使用。这里没有持久发送知识归并；实际旧 ACCEPTED_PROVEN 等有证知识不能被本次诊断覆盖。

## 期望及实值

| ID | 独立 oracle | 2026-12-06 实值 |
| --- | --- | --- |
| H01 | 同 owner 同 Permit 调两次，仅一个 HTTP 请求 | H=1、network=1、platform=1 |
| H02 | 64 非 owner 线程并发攻击、错 Prepared、烧毁后重用均不发 | H=0、platform=0 |
| H03 | 控制先在共同门内关闭，则拒绝 H、不占预算 | H=0、budget=1、platform=0 |
| H04 | H 后暂停 socket；控制取得门关闭；原固定尝试继续 | 暂停时 network=0；关闭后 platform=1、budget=0 |
| H05 | 最后时间读之前已过期则拒绝 H | H=0、platform=0 |
| H06 | 最后有效时间读后暂停到 deadline 之后，观测严格时间承诺被击穿 | COUNTEREXAMPLE：实际接受晚于 deadline、platform=1 |
| H07 | H 后实际 connect refused：只有一次网络尝试、不退预算、不准下一 H | ConnectException、MAY_HAVE_BEEN_SENT、network=1、budget=0 |
| H08 | 故意释放门再 H 的 mutant 必须被 oracle 检出 | COUNTEREXAMPLE：控制先关闭、platform=1 |

H06 使用 latch 将注入点钉在 `System.nanoTime()` 通过之后、实际接受之前；主线程等待真实单调 deadline 越过才释放。等待上限由 5 秒 latch/join 及外层 30 秒命令 timeout 限制。H08 使用 latch 固定错误顺序，不靠随机概率或仅 sleep 猜测竞争。HTTP 平台独立读取完整固定请求体才计数；adapter 的接受/网络计数与平台计数分别断言。

## 时间结论的准确限制

H06 否定的是“**一次有效时间读 + 之后另一个物理接受事件**，即证明该事件发生时仍未到期”的实现。Java 锁不阻止线程被调度暂停，也不阻止时间前进。重复一次时间读仍留下新的间隙。

它不证明所有 H 定义都不可能。另一种需明确确认的解释是把最终成功时间读本身定义为 `acceptIfValid` 的线性化点；但必须同时承诺从这一点起固定尝试已不可撤回，之后任何异常都算 H 后未知，不可退款、重领或重发，且预算/控制/上下文的保护必须和这个线性化点一致。本实验没有把该解释偷换成原合同 PASS，也没有将客户端首字节或交易所受理等同该点。

## 复现及边界

无第三方依赖，Java 25 标准 JDK（含 `jdk.httpserver`）。实测发行版 Temurin 25.0.5.1+2-LTS。

```sh
mkdir -p /tmp/lab03-handoff
/workspace/qsp-onboarding/java/tools/jdk/bin/javac -d /tmp/lab03-handoff experiments/lab-03/src/HandoffProbe.java
timeout 30 /workspace/qsp-onboarding/java/tools/jdk/bin/java -cp /tmp/lab03-handoff HandoffProbe
```

编译和运行退出码 0；输出 HANDOFF_SUITE PASS 只表示包括两个反例在内的全部 oracle 命中，**不表示原严格时间合同通过**。HttpServer 在每项完成后 stop，客户端 socket 与占用端口均 try-with-resources 回收；测试线程有界 join。不会启动外部服务、真实交易端点或数据库。

raw HTTP 的固定小响应、单连接无重送结构有利于审计，但它省略了 TLS、HTTP/2、代理、认证、真实签名、完善响应解析/资源上限及生产网络。标准 JDK 不提供硬实时调度保障；门内 CPU 操作也不承诺墙钟绝对耗时。实验提供轻量候选的并发顺序证据和严格时间反例，不提供生产可直接复用的交易适配器。

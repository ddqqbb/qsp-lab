# LAB-03 独立阅读与复验

审阅者：Codex 子代理 `contract_review`（未编写三个被测探针）。这是同一次任务、同一 Cloud 环境中的独立代理阅读与重新编译运行，不是另一独立任务、不同机器或 Human 审核。时间：2026-12-06 09:52–09:54 UTC。状态：**PASS_WITH_NOTES，仅针对实验可信度与以下声称范围；整体 N1 不可宣称 PASS。**

设计定位：`ddqqbb/qsp@46259424145700bb5bbab902073f0c6bcc083ea9`，`docs/V4.0/_draft/trading/EXECUTION.md` TR-08 §2～5 / TR-09 §1～3。实验仓库基座 `b2ab31a5a8a035557f3e80886924581043afb589`，分支 `exp/lab-03-unique-handoff`。

## 阅读与实际复跑分开记录

独立阅读了三个 Java 探针全部源码，以及 `run.sh`、`handoff-notes.md`、`transport-notes.md`。未修改被测源码。实际独立编译至 `/tmp/lab03-review/classes`，用 Java 25 Temurin `25.0.5.1+2-LTS` 运行如下四组，均退出 0：

```sh
LAB_REVIEW_JDK=/workspace/qsp-onboarding/java/tools/jdk
mkdir -p /tmp/lab03-review/classes
"$LAB_REVIEW_JDK/bin/javac" --release 25 --add-modules jdk.httpserver \
  -d /tmp/lab03-review/classes experiments/lab-03/src/*.java
timeout -k 2s 30s "$LAB_REVIEW_JDK/bin/java" --add-modules jdk.httpserver \
  -cp /tmp/lab03-review/classes HandoffProbe
timeout -k 2s 30s "$LAB_REVIEW_JDK/bin/java" --add-modules jdk.httpserver \
  -cp /tmp/lab03-review/classes AsyncBoundaryProbe
timeout -k 2s 40s "$LAB_REVIEW_JDK/bin/java" --add-modules jdk.httpserver \
  -cp /tmp/lab03-review/classes TransportProbe
timeout -k 2s 40s "$LAB_REVIEW_JDK/bin/java" \
  -Djdk.httpclient.disableRetryConnect=true \
  -Djdk.httpclient.redirects.retrylimit=1 \
  -Djdk.httpclient.enableAllMethodRetry=false --add-modules jdk.httpserver \
  -cp /tmp/lab03-review/classes TransportProbe
```

独立复跑的准确源码 SHA-256：

原始输出已随交付保存于 [review-run](review-run/)，Handoff 仅保留最终版本日志；额外清理检查的临时 harness 也在该目录，使用主实验 AsyncBoundaryProbe 一同编译即可复现。`cleanup.log` 中 latch deadline 异常是明确注入的预期路径，不是隐藏的正常套件失败。

| 文件 | SHA-256 |
| --- | --- |
| HandoffProbe.java | `d0447adf48a7e864819c21f39e3501d1dbd93f69f1f37bd0cb2f2eef5c633da5` |
| AsyncBoundaryProbe.java | `2081ec0bf51afbb6bde201318996ec1c6a5b8dc6b111cd36f17cdb490731f7cb` |
| TransportProbe.java | `3da3f882d06000fd40b88836b79df59dae2fcdbc5f019daecba0aafd12d3c831` |

Handoff 在审阅期间更新了重复 Permit 的知识分类和注入 latch 的 finally 释放；我读取差异并重新编译、复跑了上表最终版本。未把初次旧版本运行冒充最终版本证据。这里没有独立运行仅 `disableRetryConnect` 的中间配置，也没有独立复核所有 JDK 源码分支。

## 三项关键判断

1. **H 证据有用，但只是候选的责任边界。** H01～H05/H07 的客户端计数与假平台完整正文计数相互核对，H08 能检出故意提前释放门的错误实现。H06 在最后时间读后停驻，主线程实际等到单调 deadline 越过才放行，有 latch 的先后关系；故障命中不只依赖接受后的 timestamp。独立复跑得到 H06/H08 两个预期反例。它证明“先读时间，再发生另一接受事件”存在间隙；不证明所有线性化定义都不可能。`accepted.incrementAndGet()` 自身不能证明原合同所指的真实传输接受；同调用固定续体作为 H 仍是需明确接受的合同解释。64 线程测试只攻击一个内存 Permit，不证明持久 Claim 或多 JVM 防重。

2. **传输重放反例可信，候选通过范围必须有限。** 独立默认运行观察到缓冲 `HttpURLConnection` 在 EOF、RST、307、复用连接 EOF 各有 `apiCalls=1/fullRequests=2`，JDK GET 与认证正控也有两份完整请求。组合属性运行中所有 JDK 用例均为连接≤1、完整请求≤1；默认 URL 负控仍能检出两次，证明计数器没有被配置统一“关掉”。本次独立运行 `CLOSE_BEFORE_READ` 的默认 JDK 为一连接、零完整请求，未再次命中作者某次运行的两连接时序；后者只能称已观察到的可能行为，不是每次必现。`fullRequests=0` 不证明零网络字节。结论仅覆盖该发行版、本地 HTTP/1.1、这些确定故障；不覆盖 TLS、HTTP/2、代理、真实平台或所有连接池竞态。

3. **异步探针支持“API 名称不是 H 证明”，不支持更宽的禁用结论。** 实际复跑证实：指定停驻 executor 时 `sendAsync` 已返回而 body 尚未订阅；自定义可变 publisher 在返回后改变正文；提前取消可以阻止这一特定调度下的发送；自定义阻塞 `Executor.execute` 会阻塞持门调用线程。这些是公共扩展点的反例，不证明默认 executor 必然阻塞，也不证明提前取消一般能证明未发送。正常路径全部退出。另在独立临时 harness 中，于 pending `sendAsync` 后、释放 executor 前故意抛错，资源清理约 5171ms 返回，退出 0；期间停驻任务触发预期的 5 秒 latch 异常。`client.close()`/executor `close()` 本身不是严格有限时长合同，必须保留 `run.sh` 的进程级 timeout。此额外检查未发现永久 hang，不能推广为任意故障均无 hang。

## 可声称与不可声称

可声称：存在可复现的隐藏重放；指定 JDK 组合配置在当前有限故障集未重放；同调用固定续体能展示所测控制顺序与一次消费；独立事件之间的时间检查间隙有确定反例。两个负向 oracle、实际完整请求计数与故障注入计数支持这些有限结论。

不可声称：N1 全体验收通过、正式 H 定义已经批准、生产适配器可靠性已证明、所有协议路径无重送、`cancel` 证明远端未受理、真实数据库 Claim/COMMIT 未知/OS 排他/跨 JVM 恢复已验证。未接触真实账户、交易平台、TLS 或数据库。

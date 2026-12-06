# LAB-03｜唯一发送与 H 交接原语

这个实验已取得三个有区分度的结果：默认 `HttpURLConnection` 会重送 POST；固定 Java 25 的 `HttpClient` 可以用组合配置限制所测路径的尝试次数；“最后检查时间，再发生另一个 H”存在确定性的到期窗口。它们不构成完整 N1 通过。

结论、方案比较与范围见 [实验报告](../../evidence/lab-03/REPORT.md)，原始运行见 [run-20261206T095318Z](../../evidence/lab-03/run-20261206T095318Z/)。

## 复现

依赖 Java 25 JDK、Bash、GNU timeout、Python 3；不需要 Maven、数据库、第三方 Java 库或网络下载。在仓库根执行：

```sh
LAB_JAVA_HOME=/path/to/jdk-25 ./experiments/lab-03/run.sh
```

当前 Cloud 环境可直接执行 `./experiments/lab-03/run.sh`，脚本会选用已存在的 `/workspace/qsp-onboarding/java/tools/jdk`。也可用第一个参数指定一个**尚不存在**的证据目录。每次新建构建目录和证据目录；不覆盖旧结果；Java 进程和故障等待都有超时，编译产物退出时回收。

脚本实际编译全部源码，运行三个全新 JVM 传输配置以及 H/异步边界探针，保存命令、退出码、版本、源码 SHA-256 和 TSV 格式日志。退出码 0 表示所有 oracle 命中，包括必须出现的反例；不表示被测方案满足全部原合同。

| 文件 | 作用 |
| --- | --- |
| `src/TransportProbe.java` | 原始 ServerSocket 假平台独立计数；4 种客户端、响应丢失/RST/重定向/认证/503/超时/复用连接及负控，每配置 52 项 |
| `src/HandoffProbe.java` | 原调用直接继续的候选 adapter；Permit、控制顺序、预算、连接拒绝、严格到期反例、错误释放门的负控，共 8 项 |
| `src/AsyncBoundaryProbe.java` | 可控 executor、延迟 BodyPublisher 和 cancel 证明 sendAsync 返回不等同所需 H；4 项观测断言 |

所有目标均由夹具建立在 loopback 临时端口上，URI 不接收外部配置。只有无价值合成正文和认证对照字符串。原始 Socket 是实验参照；这里没有生产 TLS、真实签名、Claim COMMIT、跨 JVM 排他或恢复实现。

研究固定 `ddqqbb/qsp@46259424145700bb5bbab902073f0c6bcc083ea9` 的 `EXECUTION.md#n1-boundary`、TR-08/09。只改本实验目录及 `evidence/lab-03`，未改正式设计、共享规则或远端。

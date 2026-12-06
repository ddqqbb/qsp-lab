# LAB-03 传输子实验记录

任务：LAB-03；执行者：Codex 子代理 transport_probe；2026-12-06 UTC。设计：`ddqqbb/qsp@46259424145700bb5bbab902073f0c6bcc083ea9`，`docs/V4.0/_draft/trading/EXECUTION.md` TR-09 §1.3 / T07～08，以及 TR-08 §4.6 的“唯一一次传输尝试”。仅本地合成 HTTP；证据类别 `FAULT / PUBLIC_SPEC/SYNTHETIC_SOURCE / STATIC`。未验证真实平台、TLS、代理或全部 N1。

代码：[TransportProbe.java](../../experiments/lab-03/src/TransportProbe.java)。基座 `b2ab31a5a8a035557f3e80886924581043afb589`；被测文件以最终交付完整源码为准。JDK 为本环境 Temurin `25.0.5.1+2-LTS`；无 Maven 或第三方依赖。

## 复现

在仓库根目录，用 Java 25 的 `javac` 编译至任务独占目录，再运行同一主类；每次属性变更必须新 JVM：

```sh
javac -d /tmp/lab03-transport-classes experiments/lab-03/src/TransportProbe.java
java -cp /tmp/lab03-transport-classes TransportProbe
java -Djdk.httpclient.disableRetryConnect=true -cp /tmp/lab03-transport-classes TransportProbe
java -Djdk.httpclient.redirects.retrylimit=1 -cp /tmp/lab03-transport-classes TransportProbe
java -Djdk.httpclient.disableRetryConnect=true -Djdk.httpclient.redirects.retrylimit=1 -Djdk.httpclient.enableAllMethodRetry=false -cp /tmp/lab03-transport-classes TransportProbe
```

本次实际使用 `/workspace/qsp-onboarding/java/tools/jdk/bin/{java,javac}`。上述编译和四个运行配置均执行成功，退出码 0；每次 52 个用例、约 5 秒。早期编译有一次内部 `check` 方法遮蔽错误，限定类名后修复；不是传输观察。最终原始输出由主代理运行脚本保存。

## Oracle 和隔离

`ServerSocket` 只绑定 `127.0.0.1:0`，每个用例创建自己的服务端、线程及 socket，结束后关闭并核回收。客户端禁外部代理（JDK 显式 `NO_PROXY`），URI 只能来自本夹具。只发送固定合成正文，无实际账户、密钥或认证材料；认证正控使用无价值固定字符串，未输出认证头。

服务端完整读到请求头及 Content-Length 全正文，核正文与预置字节一致后计 `fullRequests`；另计接受连接数和实际故障注入数，客户端异常与计数独立。每种故障只在第一个测量请求注入，后续同正文请求返回 200，使隐藏重送可见。`apiCalls=1` 表示一个逻辑写调用；`REUSE_EOF` 的 GET 预热不计写调用或 fullRequests，连接数包含预热连接。该用例准确含义是“复用连接上的完整写请求后断开”，不是所有池化 stale-socket 时序。

超时设置 900ms，超时夹具保持 1200ms 后结束；有界清理最多 3 秒。`CLOSE_BEFORE_READ` 在首次 accept 后立即 RST，不读应用字节；它只证明连接尝试，不能从 `fullRequests=0` 推出没有网络写出。跨线程无任意业务等待，唯一响应延迟是明确故障注入。

负控：默认缓冲 `HttpURLConnection` 在 EOF、RST、复用连接响应丢失、307 四项中断言 `fullRequests==2`；另有显式两次应用调用对照断言计数 2。其他观测与声明有意区分：一次测试 `<=1` 不等于普遍证明。raw 代码只是新连接一次写、有限读、无自动重试的参照，不是可直接用于交易的 HTTP/TLS 实现。

## 实际结果

| 候选 / 配置 | 故障 | API写调用 / 完整请求 | 判断 |
| --- | --- | --- | --- |
| 默认缓冲 HttpURLConnection POST | 完整正文后 EOF、RST、复用连接响应丢失、307 | 1 / 2 | 明确违背唯一发送；失败已检出 |
| HttpURLConnection 固定长度 streaming + 禁 redirect | 相同故障 | 1 / 1 | 本组无完整请求重送；主运行读前 RST 为1连接/0完整请求，未证明全部底层重连路径 |
| JDK HttpClient HTTP/1.1、NEVER、无 authenticator | POST/DELETE 完整正文后 EOF、RST、复用连接响应丢失 | 1 / 1 | 本版本本组未重送 |
| 同上 GET 诊断对照 | EOF、RST、复用连接响应丢失 | 1 / 2 | 方法相关隐藏重送存在；GET不是交易候选 |
| JDK 配置 authenticator 正控 | POST 收到 401 | 1 / 2 | 认证重放与连接重试开关独立 |
| JDK 默认 POST | 首连接 accept 后立刻 RST | 1 / 1 完整请求，2 个连接 | 存在隐藏连接重试；服务端未读不证明零字节 |
| JDK 仅 disableRetryConnect=true | GET 故障、认证正控 | 1 / 2 | 该属性不是全部重试总开关 |
| JDK 两个上限属性合用 + enableAllMethodRetry=false | 全组，包括 GET/认证正控 | 每项连接≤1、完整请求≤1 | 支持继续评估的轻量候选；不证明 H |
| raw 单 socket | 所有故障 | 完整请求≤1，连接=1 | 结构简单；生产协议/TLS工作量更大 |

307、308、401、503、超时、部分响应也有覆盖。JDK NEVER 对307/308均保原响应；默认 HttpURLConnection 在307重放，在308未跟随。部分响应一律不当作受理证明；raw 输出 `INCOMPLETE_RESPONSE`。H 后的 EOF/RST/超时分类应由上层保 `MAY_HAVE_BEEN_SENT`，本夹具不生成真实受理、未受理或数据库回执证明。

`CLOSE_BEFORE_READ` 受内核时序影响：主运行默认 JDK 命中2连接/1完整请求，独立复跑为1连接/0完整请求。两次记录均保留各自含义；两连接是已经观察到的可能行为，不是每次必现的 oracle。完整 POST 后丢响应的默认 HttpURLConnection 重送则在主运行与独立复跑均检出。

## 固定 JDK 源码依据

以下路径/行号来自本次 JDK `lib/src.zip`，独立子代理只读复核；升级发行版或版本必须重新核查。源码本体未复制到仓库。

- `java.net.http/module-info.java:64–70,146–148`：公开系统属性 `disableRetryConnect`、`enableAllMethodRetry` 及 `redirects.retrylimit`；后者含 redirect **或任何失败** 的尝试上限。
- `java.net.http/jdk/internal/net/http/MultiExchange.java:97–99,415–438`：加载上限，递增 attempts，在第二次 `exch.responseAsync()` 前拒绝超上限。因此 `redirects.retrylimit=1` 虽名字易误读，却限制第二个 exchange。
- 同文件 `491–526,537–540,558–591`：本版本方法白名单仅 GET/HEAD，**不含 DELETE**。`disableRetryConnect` 只影响 ConnectException；ConnectionExpiredException、`retryAsUnprocessed` 路径需另核。属性为静态初始化，不能在同一 JVM 中途换配置做可靠对照。
- `java.net.http/jdk/internal/net/http/PlainHttpConnection.java:152–157,268–290`：同一个 exchange 内部还可重试 `connectAsync()`，不经过上述 attempt 上限；`disableRetryConnect=true` 关闭该路径。因此建议两个属性一起配置，不单用名字似乎足够的其中之一。
- `java.net.http/jdk/internal/net/http/ExchangeImpl.java:101–104`：HTTP/1.1 明确分支；`Stream.java:765–774,1854–1866` 为未实测 HTTP/2 REFUSED_STREAM/未处理重试，不能靠本地 HTTP/1.1 测试宣称已覆盖。
- `java.net.http/jdk/internal/net/http/RedirectFilter.java:64–68,96–115`：NEVER 不造后继请求；307/308跟随后保原方法。
- `java.net.http/jdk/internal/net/http/AuthenticationFilter.java:349–368,379–396` 与 `MultiExchange.java:438–469`：无 authenticator 不重放；有 authenticator 则可生成新 exchange。
- `java.base/sun/net/www/http/HttpClient.java:107–109,205–225,746–762,913–928`：`sun.net.http.retryPost` 默认 true；非 streaming POST 读取响应失败可重新连接并重写请求。

组合配置只支持“固定发行版、直接 HTTP/1.1、固定目标、禁redirect/auth、无外层retry”的有限候选。TLS、DNS多地址、代理/网关、HTTP/2、SDK上层重试未测；JDK属性是 JVM 级别，可能影响同进程合法读取重试。尤其，本实验没有为 `send` 或 `sendAsync` 证明门内无 I/O、时间线性化或不可撤回 H；这些属于独立原语实验。

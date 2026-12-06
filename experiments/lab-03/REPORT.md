# LAB-03｜唯一发送与 H 交接：研究与交付

主题：验证 N1 唯一外发与 H 交接的可实施性，寻找较轻候选。正式基线为 [ddqqbb/qsp@46259424145700bb5bbab902073f0c6bcc083ea9 · EXECUTION.md#n1-boundary](https://github.com/ddqqbb/qsp/blob/46259424145700bb5bbab902073f0c6bcc083ea9/docs/V4.0/_draft/trading/EXECUTION.md#n1-boundary)，研究 TR-08/09。

交付分支：`ddqqbb/qsp-lab:exp/lab-03-n1-handoff`；同步起点 `5a85f2f0764bf23e0b29d46eeee4616cec64a758`。2026-12-06 用户授权提交和正常推送既有成果；本次仅进行文件完整性、Git 差异及远端回读核对，**没有重新执行实验**。

原实验使用 Temurin Java 25.0.5.1+2-LTS、Linux、本地 HTTP 假平台；代码基座为 `b2ab31a5a8a035557f3e80886924581043afb589`，实际被测源码由 [SHA-256 清单](../../evidence/lab-03/run-20261206T095318Z/tested-files.sha256) 与本分支完整文件确定。原始 28 个交付文件逐字保留；本页是唯一新增的精简交付入口。旧报告中的本地分支名和“未推送”记录实验结束时状态，本次交付状态以本页所在远端分支及提交为准。

## 值得讨论的三点

| 发现与证据 | 建议与限制 |
| --- | --- |
| 默认缓冲 `HttpURLConnection` 在完整 POST 后 EOF/RST、复用连接响应丢失及 307 下，一次 API 调用产生两份完整请求。假平台独立读完整正文计数，负控与独立代理复跑均检出。 | 排除这一默认用法；一次 API 调用不能充当唯一外发证明。 |
| 固定 JDK `HttpClient` 采用 `disableRetryConnect=true`、`redirects.retrylimit=1`、`enableAllMethodRetry=false`，配合 HTTP/1.1、禁止 redirect、无 authenticator、直接连接，在本组故障中连接与完整请求均≤1。源码检查显示前两个属性分别封住内部连接重试及第二个 exchange。 | 保留为较轻候选。属性是 JVM 级别；TLS、代理、HTTP/2、DNS 多地址及升级版本未验证，不能据此认定完整 N1 通过。 |
| H06 在最后时间检查成功后暂停，越过真实单调 deadline 才继续，实际 H 接受晚于期限且发送了一份请求。共同门可以排序控制发布，但不能阻止时间前进。 | `checkTime(); ...; laterH();` 的严格时间要求未通过。优先澄清条件接受操作的线性化点，再考虑“原调用私有 adapter 接受后、释放门并直接继续传输”；不能只把 CAS、计数器、排队或 `sendAsync` 返回改名为 H。 |

原调用 adapter 的实测支持一次 Permit 消费、控制与 H 的两种先后、H 后连接拒绝仍未知且不退预算。`sendAsync` 探针揭示指定 executor/publisher 下的延迟订阅、可变正文、提前取消与同步回调阻塞；这些反例不等于默认 executor 必然阻塞。原始 Socket adapter 与受限 JDK 客户端分别验证，未集成为完整生产链路。

## 已交付的证据与复现

- [源码与复现说明](README.md)、[run.sh](run.sh)：无第三方 Java 依赖，Java 25 可执行；本次同步未运行脚本。
- [原始运行](../../evidence/lab-03/run-20261206T095318Z/)：三个配置各 52 个传输用例、8 个 H oracle、4 个异步断言；编译及五次 JVM 命令退出码均为 0。反例属于必须检出的结果，退出码 0 不代表被测方案全部合格。
- [完整研究记录](../../evidence/lab-03/REPORT.md)、[独立代理审阅](../../evidence/lab-03/review.md)及[复跑原始输出](../../evidence/lab-03/review-run/)：独立代理在同一环境复跑，不冒称不同机器、Human 认可或正式工程验收。
- [原始交付清单](../../evidence/lab-03/DELIVERY-SHA256.txt)：27 个文件哈希均核对一致，清单自身为第 28 个原文件；新交付页不改写历史清单。

停止条件已满足。完整 Claim/COMMIT 未知、OS 终生排他、多 JVM、数据库恢复、T-RECEIPT、真实平台均未验证；资金经济、N3、前端与完整交易系统未开展。全部客户端只访问本地合成夹具，没有真实账户或交易调用。只向指定实验分支正常推送，不修改 main、共享规则或正式 qsp，不强推、不自动合并。

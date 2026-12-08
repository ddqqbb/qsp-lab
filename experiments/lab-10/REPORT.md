# LAB-10｜本地秘密存储与可靠文件事务

结论：**有限实验成立，正式安全能力仍未验证**。原 AC-08 的单 master、认证记录、原操作分阶段恢复及有界存储互斥方向可行；本轮没有发现必须引入第二账本、跨存储协调平台或额外密钥服务的理由。两个平台反例值得优先讨论：JDK 原子移动会覆盖目标；关闭锁文件的别名通道会破坏实际进程排他，而 Java 锁对象仍报告有效。停用与删除必须分别证明禁止新路径、可靠停用和真实 I/O 排空。

本报告是唯一讨论入口，不是正式验收或设计吸纳。**SECRET_STORAGE_UNVERIFIED 及其他原技术待验全部保持**；P03 尚非 HUMAN_PASS，P04 未启动。

## 固定基线与实际范围

- 仓库/唯一交付分支：`ddqqbb/qsp-lab` / `exp/lab-10-secret-storage`。
- 实验起点：`26cf31db16b94d45077071abd145c9fa79aa511c`。启动实际最新 main 与立项登记均为 `2e7235aae3e9d939c82edc9af9c5cf4676bcbd55`，已从该 SHA 读取现行实验室规则；没有合并登记提交。
- 固定 V4：[`f30ae560f110653802ce7927cdc7620a78d69955`](https://github.com/ddqqbb/qsp/tree/f30ae560f110653802ce7927cdc7620a78d69955)；继承 V3：`d6932fe28e0678db858b5ad14aea20b545ca5d7e`。正式仓库仅匿名公开读取，无 checkout、写入或 PR。
- 主读 [AC-08](https://github.com/ddqqbb/qsp/blob/f30ae560f110653802ce7927cdc7620a78d69955/docs/V4.0/modules/account/SECURITY.md#ac-08) 的 secret-store / credential-record / file-publication / secret-recovery / secret-fence；为生命周期、真实锁、原表和有效决议，定点读 AC-03/09/13/15/16、TR-08、SYSTEM coordination/security/recovery、DATABASE 原三类记录、DEVELOPMENT V/X/SEC、README/WORKFLOW/PENDING 及必要 V3 来源。未通读全手册，未复制正式正文，未吸纳或复跑 LAB-03～09。
- 被测源码就是本交付的 `src/lab10/`、`native/safe_files.c` 和脚本；[源码指纹](../../evidence/lab-10/source-sha256.txt)把实际运行与完整可取得代码关联。本地提交后按授权正常推送；实际远端 SHA、文件回读和固定 REPORT 链接由最终交付回复提供，不以本地文件存在推定同步。

实际环境为非 root UID 1000、Debian 13.7、Linux 6.18.64 x86_64、`/workspace` 的 overlay 挂载；Temurin 25.0.5.1+2、SunJCE 25、NativePRNG/SUN、LinuxFileSystemProvider；gcc 14.2.0、glibc 2.41；原生 PostgreSQL 17.12、JDBC 42.7.8。PG 为新建任务独占 cluster，仅 loopback/私有 socket、随机合成 SCRAM 凭据，fsync/synchronous_commit/full_page_writes 均 on。没有 Docker、外部数据库或交易端点。详见 [环境](../../evidence/lab-10/environment.txt)及 [启动核验](../../evidence/lab-10/startup.txt)。

预算为每探针 90 秒上限、主 JVM 256MiB 堆、有限子 JVM/线程、PG 20 连接/32MiB shared_buffers；环境实测 cgroup 4 CPU、16GiB。所有秘密均完全合成，随机运行 master 仅私有运行目录/短期内存；公开输出只有非秘密身份、版本、断言和数据库状态。运行禁 core dump，没有启用 heap dump。成功复现脚本停止自己的 PG 并销毁自己的临时运行目录；这只是测试资源回收，**不是把删孤儿当恢复策略**。

## 1. 原子移动不保证无覆盖，小型平台适配有证可行

原设计已明确 ATOMIC_MOVE 的目标存在行为依实现而定，本轮把这个风险变成实际反例：在当前 JDK/provider/overlay 上，`Files.move(a,b,ATOMIC_MOVE)` 和 `SecureDirectoryStream.move` 都把既存 `b` 替换成 `a`。CREATE_NEW 的原子 0600 创建、SecureDirectoryStream、目录 FileChannel.force 则确实可用；不能把这些局部能力拼成未经验证的完整保证。

[FileProbe](src/lab10/FileProbe.java)及[实际文件证据](../../evidence/lab-10/files.txt)同时验证：最小 Linux JNI 候选用固定目录描述符、openat/O_NOFOLLOW、实际 fstat 的类型/归属/0600/nlink/大小核验、`renameat2(RENAME_NOREPLACE)`、文件/父目录 fsync 和准确回读。两个独立 JVM 同时发布同名文件，恰好一个成功，另一个得到 EEXIST，最终只有完整胜者内容。预先已存目标保持原字节；实际符号链接、硬链接、FIFO、权限变化、超限、打开后文件替换、目录替换均被对应探针拒绝。

调用方先完整认证有界记录，native 再从已打开临时对象读回并逐字节核对后发布；目标另行以可信原身份认证。严格 `proveAbsent` 必须得到实际 ENOENT、同步父目录并再次核缺失，路径/权限失败不能冒充不存在。新建必要目录的父目录也执行同步。

建议保留原能力合同：普通 JDK 能力先测，当前组合不以普通 move 兜底；可继续评估这类很小的本机适配。它不要求 JNA、KMS、守护进程或通用文件事务框架，但有 Linux/架构/libc 构建、显式 native access、内存/句柄审查与目标平台验证成本。这里只验证 ASCII 根路径和至多 64 级目录；不是跨平台库。

边界须保留：祖先所有者及安装命名空间的信任是前提，不是本探针已经认证的部署事实。目录受控、唯一合法写者及同一互斥也是前提。Linux unlinkat 的最终名字检查和 unlink 不是单一条件删除原语；本轮检测了指定替换调度，**不宣称抵御任意恶意同 UID/root 的每个竞争窗口**，也不改变原同机 master 威胁模型。详见 [适配说明与代价](native/README.md)。

## 2. 终生 FileLock 还必须约束实际句柄生命周期

独立 JVM 验证：固定 inode 上一个 JVM 持锁时，竞争者不能获锁；对该任务持锁 JVM 实际 SIGKILL 并观察其退出后，新 JVM 可以取得同一 inode 的锁。测试没有替换或 unlink 锁文件。

但另一组真实反例显示：持锁 JVM 再打开同 inode 的第二个 FileChannel 并关闭它，原对象的 `FileLock.isValid()` 仍为 true，第二个 JVM 却已 `LOCK_HELD`，原 JVM 同时仍活着。[源码](src/lab10/FileProbe.java)的 `ALIAS_CLOSE` 夹具与[日志](../../evidence/lab-10/files.txt)保留这条失败因果链。

建议在 TR-08/AC-08 工程落实时明确：固定锁身份、唯一专用锁通道、禁止对锁文件做别名打开/关闭及替换，不把 isValid 当独立 OS 排他证明。其余秘密文件描述符不是该锁 inode，不受这个特定别名问题影响。此处增加的是可执行约束与反例，不是第二套锁平台；完整应用中的第三方库、诊断路径、重连及锁句柄泄露仍待审验。

## 3. 原记录足以支持轻量恢复，删除许可不能从“已禁止”推出来

[CrossStoreProbe](src/lab10/CrossStoreProbe.java)使用真实 PG 的 account_secret_store / account_operation / account_credential 最小子集；预留只在原操作内，成功最终事务才插入 STAGED 和原回执。原键排他覆盖空键；不存秘密、明文 hash 或可重放请求。文件 I/O 与 DB 提交保持分离，K1 CURRENT 不随候选 K2 失败而切换。

独立预期和实值见[跨存储证据](../../evidence/lab-10/cross-store.txt)：

| 实际故障/反例 | 独立预期及实际结果 |
| --- | --- |
| 原预留 COMMIT 已成但响应丢失 | 调用者 08006；独立原操作为 RESERVED，无 credential、可信最终路径缺失；原输入不证时不接任意新输入续办。 |
| 文件可靠后，COMMIT 请求被代理截获且未转发 | 调用者 08006；旧 backend 结束，新连接/原键排他/新 RC 查到 RESERVED；只登记原认证文件，恢复 APPLIED。 |
| 文件可靠后，服务端 COMMIT 完成但响应被丢弃 | 代理实际观察 CommandComplete(COMMIT)及 ReadyForQuery(I)，不转给调用方；调用者 08006；独立查到 APPLIED，返回原结果。 |
| 上述两类 stage 恢复 | 文件字节、ref 均未改变，恢复加密次数 0，K1 仍 CURRENT。 |
| 实际 unlink+目录同步后，删除回执 COMMIT 响应丢失 | 独立查到 DISABLED/DELETED_PROVEN 与原删除回执；原 stage 历史仍在。删后敏感重提内容不可证明，不重建。 |
| 子 JVM 在完整临时写入后/文件 fsync 后退出 | native 精确阶段命中，退出码 81/82；实际 JVM 已退出后协调器获锁，可信最终路径缺失，原临时文件仍在；本实验保守终结原操作，不用任意新输入替代、不扫描领用临时文件。 |
| 子 JVM 在 rename 后/目录 fsync 后退出 | 命中 83/84；获锁后重新同步并安全认证准确原目标，只续原 STAGED，不重加密。 |
| 同键不同内容/错 operation、已存在目标、未登记孤儿 | 精确短期等价比较拒异内容；错可信身份拒认证；不覆盖既存目标；孤儿文件保留但不能登记为 STAGED。 |
| master 初始化/旧存储负例 | 预登记 keyId→原文件→技术 READY；文件已成、回执前中断只恢复原 master；实际加载守卫拒旧引用下缺 master、EXPECTED 候选丢失、错 keyId、31 字节文件，保文件/原状态，不重建。 |

协议故障由 [PgCommitProxy](src/lab10/PgCommitProxy.java)仅针对任务连接的真实 PostgreSQL 帧注入；包含命中、转发与服务端结果标志、调用者 SQLSTATE、旧 backend 结束及独立数据库结果。普通异常/回滚没有被计作 COMMIT 未知。初始化回执中断是省略后续事务的普通阶段中断；没有声称初始化全部未知组合已验。

进程故障部分是测试协调器串行转移锁、启动/等待子 JVM 的夹具，**不是产品 JVM 释放后重取“终生锁”的实现建议**；独立 JVM 锁竞争、别名失效及进程退出由 FileProbe 单独实测。前两阶段的临时文件并非原则上永不能恢复：若原操作、准确临时对象及原内容均能证明，另有合法续办空间；本轮没有自动领用或实现这条路径。

[FenceProbe](src/lab10/FenceProbe.java)把真实线程屏障放到临时文件已写且实际 fsync 完成的位置，配真实 PG 与独立连接状态回读，验证[停用/删除证据](../../evidence/lab-10/fence.txt)：

- 排队尚未取得存储互斥的旧 worker，在可靠停用后被互斥内新准入头拒绝；旧 token 不能从新头重新领代次。
- 旧 worker 已获准且实际 I/O 在途时，停用可以提交；旧 I/O 可完成，但最终短事务的持久栅栏拒绝迟到 STAGED。删除线程真实排队等待同一互斥，此时业务门可取得；实际排空后才删除、同步、记录原回执。
- 已发布文件不授新 STAGED；删除完成后旧 token 不再发布相同 ref。文件删成、回执事务尚未开始时仍是 DISABLED/PENDING，沿原删除身份重新证明缺失；权限异常继续 PENDING。
- 文件线程不取业务门，因此门内在尝试停用 COMMIT **之前**先发布保守禁止头，失败/未知不默认重开；但这个头不授删除许可。另一个仅在停用已提交/准确原结果重建后成立的证明才准 unlink。真实回滚负例显示：禁止头仍关闭，但无可靠停用时文件和原数据库状态保留。
- 故意删掉最终数据库栅栏，会在已停用 store 中产生 STAGED；故意略过实际 I/O 排空，即使同步后查无文件并写了 DELETED 回执，旧 worker 随后仍能发布该 ref。这两个错误实现都被独立预期识别。

候选只需原操作/凭据/存储记录、有限不可变内存头、一个有界互斥和原可靠回执。禁止头与删除证明可在同一个小型头中分字段，不是第二账本。生产还须统一完整共同资源次序、实际文件证据和跨 owner 事务；实验 schema 的精简阶段名不是对正式业务状态的修改。

## 密码学与证据边界

[CredentialRecord](src/lab10/CredentialRecord.java)及[CryptoProbe](src/lab10/CryptoProbe.java)保留32字节 master、每次安全随机12字节 nonce、128位 tag、原始连续头 AAD、准确可信不可变身份、严格大端长度/UTF-8 和整个记录65536字节上限。以单次 doFinal 在私有缓冲中完成认证，明文结构全部合法后才返回 Material；关闭时清零所拥有的可变数组。

[密码学日志](../../evidence/lab-10/crypto.txt)包含公开 AES-256-GCM 已知答案、独立 v1 编码/解码对照、原字节回读、错 master/tag/AAD/全部身份、截断/尾随/恶意长度/非法 UTF-8、合法 tag 的非法明文以及65536/65537边界。42项断言通过、253次拒绝、失败调用返回材料0。观察到本 provider 的 update 在坏 tag 前也没有输出，但实现安全性不依赖这个观察，仍不对外流式释放。自报文件身份的错误验证方式被反例识别。

有限随机 nonce 样本不证明不碰撞，也不证明生产每 key 历史调用量；原2^32边界不变。本轮没有持久逐 nonce 账本、明文缓存或秘密 hash，读/恢复不会因获得旧结果再加密。格式接受只是技术读取；没有验证、绑定、READ、TRADE、Claim/Permit/H 或业务许可授予。

| 证据类别 | 本轮边界 |
| --- | --- |
| 密码学/格式 | 当前 Java25/SunJCE 的合成 v1 实测；非跨 JDK/provider/版本兼容证明，非真实适配秘密格式验证。 |
| OS/文件系统 | 当前 Linux/overlay 的真实 syscall、目录对象、竞争、返回值与回读；未测断电、设备掉写/故障、overlay 下层物理介质、其他文件系统/Windows/macOS。 |
| PostgreSQL | 真实独占原生 PG；原三表最小子集和真实协议 COMMIT 未知；非 Testcontainers、完整 Account schema/HTTP/业务模块或全部恢复组合。 |
| 并发/进程 | 真线程、双 JVM、SIGKILL、native _exit、实际锁等待/退出；有限确定调度。内存头重建是同进程重建，未冒称完整应用重启。 |
| 恢复与持久性 | 子进程退出后的原文件核证、数据库原结果恢复已验；本轮未新增 PG 正常重启测试，未做主机/设备断电、故障转移、完整灾后/备份恢复。 |
| 安全/责任 | 同机自动解锁原威胁模型保持；无真实账户、远端吊销、实际私有交接、物理安全擦除或主机全面失陷防护证明。 |

## 复现与停止

复用已发布环境，无新增下载/安装。从仓库执行：

```sh
bash experiments/lab-10/run.sh /workspace/lab10-evidence-new
```

输出目录必须不存在；脚本自动创建任务私有运行根和新 PG。默认 JDK/PG/JDBC 路径为已发布环境路径，可用 `LAB10_JDK`、`LAB10_PGBIN`、`LAB10_PGSHARE`、`LAB10_JDBC` 指定经核验安装；JDBC42.7.8 SHA-256在脚本中固定。所有子源、native编译命令、运行脚本随分支可取得，无二进制或构建缓存。成功退出与各子命令见 [commands](../../evidence/lab-10/commands.txt)、[exit](../../evidence/lab-10/exit.txt)。

运行归属：整套运行退出0，保留[当时源码指纹](../../evidence/lab-10/source-sha256-full-suite.txt)。随后仅加强 FenceProbe 的原删除身份重建核对，重新编译并在本任务独占 PG 的全新 schema/目录定点复跑，退出0；最终 fence.txt 对应修后源码，其余源码及证据不变。[复跑记录](../../evidence/lab-10/targeted-fence.txt)与最终 source-sha256.txt明确区分这两次验证，没有把旧整套退出状态当修后整套重跑。

核心假设已有正例、真实失败对照与条件性结论，继续扩成完整凭据服务没有本轮必要收益。建议 ChatGPT/Human 优先审阅两个平台反例和禁止头/删除证明的区分，再决定目标部署平台的定点验证。没有吸纳正式设计，没有关闭待验，没有清理实验分支，也没有启动 LAB-11。

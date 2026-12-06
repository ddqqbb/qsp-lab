# LAB-04 独立求解器审阅

审阅者：`solver_theory_lab04`，未编写 Java 求解器或 Python oracle。2026-12-06 UTC；同任务、同 Cloud 环境的独立代理阅读及重新编译运行，不是独立机器、Human 认可或生产能力验证。结论：**PASS_WITH_NOTES，限本实验所表示的固定有限费用函数与用途域。**

静态核对：精确网格及开闭界、负 tick 索引、仿射正/零/负系数、单 ceil 加仿射项的整数净步进等价式、未知前缀、费用下降的分段边界、STOP 最低价后验静态校验、PROFIT 最终取高后重核。

关键证明：失败点 k 所在区间内若 f_s 不减，则所有 p_i<(C+M+f_s(p_k))/q 均必失败，允许跳到该界向上对齐的 tick；收益本身不必单调。跳跃以该情景证据区间为界，一个完整已知失败情景可独立排除其他情景未知的点。单 ceil 反算基于 `ceil(x)≤整数` 当且仅当 `x≤该整数`，已检查整数净步进为负、零及正的情况。

审阅发现的两项实现问题已修正后复验：科学计数法可在预算外造成巨大 pow 分配，改为有长度上限的纯十进制/有理数字面量；初始必要下界超过有限域时，排除计数改为裁剪到域末后一 tick。没有实际尝试危险大分配。

## 实际独立复跑

独立编译 `ExactExit.java`、`SolverProbe.java` 及 `/tmp/lab04-review/ReviewMain.java`；临时入口仅依次调用 `SolverProbe.fixtures(Path.of(args[0]))`、`negativeControls()`、`limits()`，没有调用 benchmark。Java 为 Temurin 25.0.5.1+2-LTS；编译使用 `javac --release 25`，执行 `timeout --kill-after=2s 35s java -Xmx256m -cp /tmp/lab04-review/classes ReviewMain fixtures/lab-04/cases.tsv`；编译与执行均退出 0。

复核入口和原始输出已保存于 [review-run](review-run/)，无需依赖临时路径取得材料。

```text
ORACLE PASS cases=626; algorithm-checks=1878; max-intermediate-bits=180
SCAN work=60707; visited=7191
JUMP work=23498; visited=1987
STRUCTURED work=20510; visited=1421
COUNTEREXAMPLE blind-binary: returned=100.10; previous=100.09-fails; true-minimum=100
QUOTE minimum=100; bid=100.01; chosen=100.01; exact-result=BLOCKED; no-repricing
LIMITS work/bit/deadline=>RESOURCE_LIMIT; unproven-domain=>UNKNOWN; executable-price=none
```

| 复跑输入 | SHA-256 |
| --- | --- |
| ExactExit.java | `f223ff93fa8f12c8a83b0fbc6345e53cf14b05905053399c3af7cfb1d684ef52` |
| SolverProbe.java | `cf8f4ae997d41ac79c3425b342651ba4e0fda40f047cd8dbfb89525e7c58d391` |
| cases.tsv | `075844acba56e1a627c530a07a57d16120d0e7163faab107bc2610df45635c56` |
| oracle.py | `50390c8495cba682090798c677f492da057c91ab483ef8901edf0c0f14cd957b` |

计量同时列情景、项、域与区间证明工作；没有发现将组合枚举藏成单个证明单位的路径。输入解析在 solve 计时/预算之外，比较使用同一不可变模型；这是明确的测量边界。位宽与算术限制是保守资源上限，非通用 JVM 内存/硬实时保证。

本次没有独立重跑性能 benchmark、收费分割穷举或真实来源；不把当前有限夹具通过推广为任意费用函数、未知价格域或生产求解能力。费用证明另有子任务推导与穷举。建议保留现有原设计快路径及有证区间跳跃，不扩展 Euclidean 通用求解器。

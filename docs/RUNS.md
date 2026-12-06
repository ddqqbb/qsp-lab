# 在办实验

仅记录尚未处置的实验。实际分支与 HEAD 以远端为准；已吸纳或放弃并确认清理后删除对应行，不留已完成列表。由维护者更新。

| 实验 | 主题 | 分支 | 状态 |
| --- | --- | --- | --- |
| LAB-03 | N1 唯一发送与 H 交接原语（TR-08/09） | [exp/lab-03-n1-handoff](https://github.com/ddqqbb/qsp-lab/tree/exp/lab-03-n1-handoff) | 已交付，ChatGPT 审阅 PASS_WITH_NOTES（非独立复跑）；按 Human 要求暂缓讨论，待正式手册编制适当收口后再议。三点：默认缓冲 HttpURLConnection 隐藏重送反例；受限 JDK HttpClient 轻量候选；H 最终时效检查至接受的竞争窗口及条件接受线性化（优先讨论）。均未获正式吸纳决议，N1 工程待验不变；不启动复验。见[固定报告及证据](https://github.com/ddqqbb/qsp-lab/blob/7a8cdf2d911d1f2304b715b3412ba9da4cad884d/experiments/lab-03/REPORT.md)。 |
| LAB-04 | 精确退出价格求解与收费证明（PF-27/29，按需 PF-26/28/30/31） | [exp/lab-04-exit-price](https://github.com/ddqqbb/qsp-lab/tree/exp/lab-04-exit-price) | 已交付，ChatGPT 审阅 PASS_WITH_NOTES（非独立复跑）；按 Human 要求暂缓讨论。原固定单位紧界保留，混合收费纯路径 max 漏算反例（8.6＞8），有证粒度条件优化；有证区间跳跃（案例 11001→3 tick）与特定单 ceil 精确反算；4096 仍可能耗尽，区分资源受限/无解。建议保留原保护及轻量快路径，不引入通用优化器；均未获正式吸纳决议，真实来源和共享资源预算仍待验，不启动复验。见[固定报告及证据](https://github.com/ddqqbb/qsp-lab/blob/30dff2060a38aedb8441c8006281e4a433d99313/experiments/lab-04/REPORT.md)。 |
| LAB-05 | 精确经济更正闭包（PF-25/03，按需 PF-20～24） | [exp/lab-05-economic-closure](https://github.com/ddqqbb/qsp-lab/tree/exp/lab-05-economic-closure) | 已交付，ChatGPT 审阅 PASS_WITH_NOTES（非独立复跑）；按 Human 要求暂缓讨论。三点：有证且无后续量/成本注入的份额直接成本公式 C×d/Q（216 例对照一致），原正确约分顺序法亦无必然指数分母膨胀；公共整数余数分配有条件优化，费用 3→4、权重 1:3:3 的目标差额为 [-1,+1,+1]，不能直接分配增量；按实际分量依赖定位闭包，数值不变仍核依赖，优先既有关系及普通索引，不预建全局图平台。均未获正式吸纳决议，生产闭包、动态索引及资源预算、T-ECON 持久事务、真实来源及 NAV/资金责任仍待验；不启动复验。见[固定报告及证据](https://github.com/ddqqbb/qsp-lab/blob/103d332f51cb17f84fa2372001f90998c68f5f66/experiments/lab-05/REPORT.md)。 |
| LAB-06 | N3 核清证据可满足性与最小闭包（AC-06/07，按需 AC-01/03/04/05、PF-10 及必要接缝） | [exp/lab-06-reconciliation](https://github.com/ddqqbb/qsp-lab/tree/exp/lab-06-reconciliation) | Human 已授权；待启动云实验。固定正式设计基线 10c9aae271b47c0836ee93ed5c60e10e93edc571；独立合成验证正常核清成功路径、R/C/G、外部逻辑边界/事件桥、实际动作必要证据闭包及当前性；探索有证轻量判定，不降低原保护。不依赖 LAB-03～05，不验证真实来源能力、完整数据库事务或正式交易许可。成果须正常推送本分支并回读。 |

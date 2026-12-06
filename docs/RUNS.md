# 在办实验

仅记录尚未处置的实验。实际分支与 HEAD 以远端为准；已吸纳或放弃并确认清理后删除对应行，不留已完成列表。由维护者更新。

| 实验 | 主题 | 分支 | 状态 |
| --- | --- | --- | --- |
| LAB-03 | N1 唯一发送与 H 交接原语（TR-08/09） | [exp/lab-03-n1-handoff](https://github.com/ddqqbb/qsp-lab/tree/exp/lab-03-n1-handoff) | 已交付，ChatGPT 审阅 PASS_WITH_NOTES（非独立复跑）；按 Human 要求暂缓讨论，待正式手册编制适当收口后再议。三点：默认缓冲 HttpURLConnection 隐藏重送反例；受限 JDK HttpClient 轻量候选；H 最终时效检查至接受的竞争窗口及条件接受线性化（优先讨论）。均未获正式吸纳决议，N1 工程待验不变；不启动复验。见[固定报告及证据](https://github.com/ddqqbb/qsp-lab/blob/7a8cdf2d911d1f2304b715b3412ba9da4cad884d/experiments/lab-03/REPORT.md)。 |
| LAB-04 | 精确退出价格求解与收费证明（PF-27/29，按需 PF-26/28/30/31） | [exp/lab-04-exit-price](https://github.com/ddqqbb/qsp-lab/tree/exp/lab-04-exit-price) | Human 已授权；待启动云实验。固定正式设计基线 466b214af47ce98adf8c1dc36c37fd7e020401ee；独立验证收费有限上界、非单调最低 tick 求解及候选算法正确性与成本；不依赖 LAB-03，不涉及真实收费能力或正式开发。成果须正常推送本分支并回读。 |

# 首次集成的脚本失败（不计整轮通过）

实际执行 `bash experiments/lab-07/run.sh evidence/lab-07/development-01`。
Java 日志最后为 `PASS 261 elapsed_ms=7650`，随后执行器收到：

```text
/workspace/qsp-lab-lab07/experiments/lab-07/run.sh: line 108: unexpected EOF while looking for matching `"'
```

该脚本及 pg.sh 在执行中被并行静态修改（调整清理限时、javac堆上限），导致运行 shell 读取位置与改写后的正文不一致。运行后 `bash -n` 成功，原记录散列与当时最终脚本已不相同。`exits.tsv` 如实保留：Java退出0、所属实例cleanup退出0、suite退出2；独立psql与重启步骤未执行。

各写入者停止修改后，根任务补充精确故障异常和完整原子集合断言，再运行 `../final/`。最终执行及独立数据库回读均成功。这里保留首轮实际日志、执行命令、退出码及当时文件散列作诊断，不将首轮当作完整数据库交付验证。没有因该失败丢失业务数据；全部输入为本任务合成数据。

# RAG 离线评测

Java 侧用真实对话链路按策略导出样本，Python 侧用 RAGAS 打分，两边只通过 `out/<模式>-<策略>/run.jsonl` 交接。

## 1. 导出样本（Java）

IDEA Run Configuration 的 Active profiles 填 `local,eval`，工作目录保持 `jotang-ai-app`。
`EvalRunner` 会遍历评测模式 × 已注册的检索策略（`jotang.ai.eval.strategies` 留空即全部），
每个组合内并发调用 `ChatService.answerForEval`（空历史、不限流、不落库、temperature 0），
输出 `eval/out/<模式>-<策略>/run.jsonl` 后进程退出。文件仍按题目原顺序写，方便 diff。

并发数由 `jotang.ai.eval.concurrency` 控制（环境变量 `JOTANG_EVAL_CONCURRENCY`，默认 4）。
DeepSeek 侧超过 4 并发容易排队超时，失败题会计入汇总并让退出码非零。

| 模式 | 含义 |
|---|---|
| `forced` | 直接用问题检索一次，命中块按原顺序拼进消息；检索指标可归因 |
| `tool` | 模型自主决定是否检索、检索什么；评的是整个 agent |

模式由 `JOTANG_EVAL_MODES` 控制，未设置时取 `application-eval.yaml` 里的默认值。需要和工具调用对比时：

```powershell
$env:JOTANG_EVAL_MODES = "forced,tool"
$env:JOTANG_EVAL_STRATEGIES = "dense"
```

命令行等价方式（先确保 Nacos、MySQL、Qdrant 已启动）：

```powershell
cd D:\projects\jotang\jotang-note
.\mvnw.cmd -pl jotang-ai-app -am install -DskipTests
cd jotang-ai-app
..\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local,eval"
```

## 2. 打分（Python）

```powershell
cd D:\projects\jotang\jotang-note\eval
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
Copy-Item .env.example .env
# 编辑 .env，填入 DEEPSEEK_KEY、SILICONFLOW_KEY

# 每个（模式, 策略）组合跑一次打分
.\.venv\Scripts\python.exe run_eval.py --input out\forced-dense-k4-t0.5\run.jsonl

# 汇总所有已打分的结果
.\.venv\Scripts\python.exe compare.py
```

用 `.venv\Scripts\python.exe` 直接调用可绕开 PowerShell 执行策略对 `Activate.ps1` 的限制。

产物：

| 文件 | 内容 |
|---|---|
| `out/<模式>-<策略>/report.csv` | 每题回答、上下文与各指标得分 |
| `out/<模式>-<策略>/summary.json` | 该组合各指标均值、样本数、空检索样本数 |
| `out/compare.csv` | 各组合指标并排对比，含 commit |
| `out/compare.md` | 可直接粘贴的对比表 |
| `.cache/` | judge 调用缓存，重跑同一批题不重复花钱 |

## 3. 重排变体

`eval` profile 下额外注册了两个变体，只在评测时存在：

| 策略名 | 含义 |
|---|---|
| `dense-k4-t0.3` | 对照：低阈值直接取前 4，和实验组共用候选池 |
| `dense-k20-t0.3-rerank-bge-k4` | 实验：召回 20，用 `BAAI/bge-reranker-v2-m3` 重排取前 4 |

只跑重排对比：

```powershell
$env:JOTANG_EVAL_MODES = "forced"
$env:JOTANG_EVAL_STRATEGIES = "dense,dense-k4-t0.3,dense-k20-t0.3-rerank-bge-k4"
```

rerank 的 key 默认复用 `JOTANG_EMBEDDING_API_KEY`；要单独配置时设 `JOTANG_RERANK_API_KEY`。
rerank 调用失败会让该题记为失败并退出非零，不会静默退回原顺序。

## 4. 新增策略

1. 实现 `KbRetriever`，`name()` 全库唯一；
2. 评测变体标 `@Component @Profile("eval")`，或加在 `EvalRerankConfig` 里；
3. 线上用 `jotang.ai.rag.strategy` 选择，评测留空 `strategies` 时自动纳入。

新策略优先用 `forced` 模式比较，确认后再看 `tool` 模式的端到端效果。

## 5. 指标与字段

| 指标 | 需要字段 | 说明 |
|---|---|---|
| `faithfulness` | response + contexts | 回答是否有上下文支撑 |
| `answer_relevancy` | user_input + response | 是否答到点上，需要 embedding |
| `context_recall` | contexts + reference | 标准答案里的信息是否被检索到 |
| `llm_context_precision_with_reference` | contexts + reference | 相关块是否排在前面 |
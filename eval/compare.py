#!/usr/bin/env python3
"""汇总 out/<策略>/summary.json，输出策略对比表。"""

import json
import subprocess
from pathlib import Path

import pandas as pd

EVAL_DIR = Path(__file__).resolve().parent
OUT_DIR = EVAL_DIR / "out"
MAIN_COLUMNS = [
    "samples",
    "faithfulness",
    "answer_relevancy",
    "context_recall",
    "llm_context_precision_with_reference",
    "empty_context_samples",
]


def git_commit() -> str:
    try:
        return subprocess.check_output(
            ["git", "-C", str(EVAL_DIR), "rev-parse", "--short", "HEAD"],
            text=True,
            stderr=subprocess.DEVNULL,
        ).strip()
    except (OSError, subprocess.CalledProcessError):
        return "unknown"


def format_cell(value: object) -> str:
    if isinstance(value, float):
        return f"{value:.4f}"
    return str(value)


def to_markdown(frame: pd.DataFrame) -> str:
    columns = ["策略"] + list(frame.columns)
    lines = [
        "| " + " | ".join(columns) + " |",
        "|" + "|".join(["---"] * len(columns)) + "|",
    ]
    for label, row in frame.iterrows():
        lines.append("| " + " | ".join([str(label)] + [format_cell(v) for v in row]) + " |")
    return "\n".join(lines)


def main() -> None:
    rows = []
    for path in sorted(OUT_DIR.glob("*/summary.json")):
        summary = json.loads(path.read_text(encoding="utf-8"))
        summary.setdefault("label", path.parent.name)
        rows.append(summary)
    if not rows:
        raise SystemExit(f"{OUT_DIR} 下没有 summary.json：先对每个策略跑 run_eval.py")

    frame = pd.DataFrame(rows).set_index("label")
    frame.insert(0, "commit", git_commit())
    frame.to_csv(OUT_DIR / "compare.csv", encoding="utf-8-sig")

    columns = [column for column in MAIN_COLUMNS if column in frame.columns]
    markdown = to_markdown(frame[["commit", *columns]])
    (OUT_DIR / "compare.md").write_text(markdown + "\n", encoding="utf-8")
    print(markdown)
    print(f"\n明细：{OUT_DIR / 'compare.csv'}")


if __name__ == "__main__":
    main()

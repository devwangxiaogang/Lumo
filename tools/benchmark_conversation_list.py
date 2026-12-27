"""Exercise Lumo's list projection with deterministic synthetic rows, offline.

Run with Python 3.10+ from any directory. The script never opens a device or app database.
No thresholds are asserted for elapsed time. Check proportions on the same machine.
"""
from __future__ import annotations

import json
import re
import sqlite3
import statistics
import time
from pathlib import Path

APP = Path(__file__).resolve().parents[1] / "app"
SCHEMAS = APP / "schemas/com.yuguang.lumo.data.local.AppDatabase"
STORE = APP / "src/main/java/com/yuguang/lumo/data/local/ChatStore.kt"
# 1.4 / f4b37c2 / ConversationDao.observeSummaries. The older list fetched usage and
# the entire last message even though the actual UI showed at most 120 characters.
BASELINE = """
SELECT c.id AS id, c.title AS title, c.provider AS provider, c.model AS model,
       c.systemPrompt AS systemPrompt, c.updatedAt AS updatedAt, c.pinned AS pinned,
       c.thinking AS thinking,
       (SELECT m.content FROM messages m WHERE m.conversationId = c.id
        ORDER BY m.createdAt DESC, m.id DESC LIMIT 1) AS preview,
       (SELECT COALESCE(SUM(m2.promptTokens + m2.completionTokens), 0) FROM messages m2
        WHERE m2.conversationId = c.id) AS totalTokens
FROM conversations c ORDER BY c.pinned DESC, c.updatedAt DESC
"""


def current_sql() -> str:
    source = STORE.read_text(encoding="utf-8").split("fun observeLibraryRows(", 1)[0]
    part = source.rsplit("@Query(", 1)[1]
    sql = re.search(r'"""(.*?)"""', part, flags=re.S)
    if sql is None:
        raise ValueError("List projection changed. Update the benchmark extractor.")
    return sql.group(1)


def database(schema: int) -> sqlite3.Connection:
    db = sqlite3.connect(":memory:")
    db.execute("PRAGMA foreign_keys=ON")
    doc = json.loads((SCHEMAS / f"{schema}.json").read_text(encoding="utf-8"))
    for entity in doc["database"]["entities"]:
        name = entity["tableName"]
        if name not in {"conversations", "messages", "message_attachments"}:
            continue
        for stmt in [entity, *entity.get("indices", [])]:
            db.execute(stmt["createSql"].replace("${TABLE_NAME}", name))
    chats = []
    messages = []
    for idx in range(1, 1213):
        empty = idx > 15 and idx % 5 == 0
        chats.append((idx, f"演示 {idx}", "DEEPSEEK", "offline", "", 1_000_000 - idx,
                      int(idx in (1, 10, 35)), 0, 0 if empty else 2 * idx))
        if not empty:
            messages += [(idx, "USER", "周五的会议要改时间吗？", 2 * idx - 1),
                         (idx, "ASSISTANT", "会议时间请先确认时区。" + "回复" * (idx % 11), 2 * idx)]
    db.executemany(
        "INSERT INTO conversations(id,title,provider,model,systemPrompt,updatedAt,pinned,thinking,leafMessageId)"
        " VALUES(?,?,?,?,?,?,?,?,?)", chats)
    append(db, messages)
    return db


def append(db: sqlite3.Connection, messages: list[tuple]) -> None:
    db.executemany(
        "INSERT INTO messages(conversationId,role,content,reasoning,status,error,createdAt,"
        "promptTokens,completionTokens,toolTrace,parentId) VALUES(?,?,?,'','DONE','',?,2,8,'',0)",
        messages,
    )
    db.commit()


def run(sources: list[tuple[sqlite3.Connection, str]]) -> dict:
    times = [[], []]
    visible = []
    sizes = []
    for db, sql in sources:
        cursor = db.execute(sql)
        keys = [v[0] for v in cursor.description]
        rows = [dict(zip(keys, r)) for r in cursor.fetchall()]
        visible.append([tuple(r[k] for k in ("id", "title", "provider", "model", "updatedAt", "pinned")) +
                        ((r["preview"] or "")[:120],) for r in rows])
        sizes.append(sum(len((r["preview"] or "").encode()) for r in rows))
    assert len(visible[0]) == 1212 and visible[0] == visible[1]
    # Warm both projections twice. Alternate first position each round.
    for iteration in range(13):
        for i in [0, 1] if iteration % 2 == 0 else [1, 0]:
            db, sql = sources[i]
            start = time.perf_counter_ns()
            result = db.execute(sql).fetchall()
            elapsed = (time.perf_counter_ns() - start) / 1e6
            assert len(result) == 1212
            del result
            if iteration >= 2:
                times[i].append(elapsed)
    return {"messages": sources[0][0].execute("SELECT COUNT(*) FROM messages").fetchone()[0],
            "preview_bytes": sizes, "median_ms": [round(statistics.median(t), 3) for t in times],
            "samples": len(times[0]), "same_visible_items": True}


def main() -> None:
    sources = [(database(7), BASELINE), (database(8), current_sql())]
    try:
        small = run(sources)
        payload = [(idx, "ASSISTANT", "完整回答" * 1500 if j == 399 else "普通片段" * 20,
                    3_000_000_000_000 + j) for idx in range(1, 51) for j in range(400)]
        for db, _ in sources:
            append(db, payload)
        large = run(sources)
        print(json.dumps({"versions": ["1.4", "candidate"], "short": small, "long": large}, indent=2))
    finally:
        for db, _ in sources:
            db.close()


if __name__ == "__main__":
    main()

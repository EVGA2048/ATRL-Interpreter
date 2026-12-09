#!/usr/bin/env python3
"""Exercise the shipped migration SQL against synthetic v1 data; no device data."""
from pathlib import Path
import re
import sqlite3

source = (Path(__file__).resolve().parents[1] /
          "app/src/main/java/net/astrolab/interpreter/AssistantEngine.kt").read_text()
schema = re.findall(r'db\.execSQL\("(CREATE (?:TABLE assistant_\w+|INDEX assistant_\w+)[^"]+)"\)', source)
assert len(schema) == 3, schema
copy_sql = re.search(r'db\.execSQL\("(INSERT INTO assistant_messages\(id,thread_id,user,text\) SELECT [^"]+)"', source).group(1)

for count in (0, 100):
    db = sqlite3.connect(":memory:")
    db.execute("PRAGMA foreign_keys=ON")
    db.execute("CREATE TABLE chat(id INTEGER PRIMARY KEY AUTOINCREMENT,user INTEGER NOT NULL,text TEXT NOT NULL)")
    db.execute("CREATE TABLE memory(id INTEGER PRIMARY KEY, title TEXT)")
    db.execute("INSERT INTO memory VALUES(1,'shared fact')")
    rows = [(i + 30, i % 2, f"旧消息 {i}") for i in range(count)]
    db.executemany("INSERT INTO chat VALUES(?,?,?)", rows)
    db.commit()
    with db:
        for statement in schema:
            db.execute(statement)
        if count:
            thread = db.execute("INSERT INTO assistant_threads(title,updated) VALUES('legacy',1)").lastrowid
            db.execute(copy_sql, (thread,))
            assert db.execute("SELECT id,user,text FROM assistant_messages ORDER BY id").fetchall() == rows
        db.execute("DROP TABLE chat")
    assert db.execute("SELECT COUNT(*) FROM assistant_threads").fetchone()[0] == bool(count)
    a = db.execute("INSERT INTO assistant_threads(title,updated) VALUES('A',2)").lastrowid
    b = db.execute("INSERT INTO assistant_threads(title,updated) VALUES('B',3)").lastrowid
    db.executemany("INSERT INTO assistant_messages(thread_id,user,text) VALUES(?,?,?)",
                   [(a, 1, f"A {i}") for i in range(205)] + [(b, 1, "B secret")])
    assert db.execute("SELECT COUNT(*) FROM assistant_messages WHERE thread_id=?", (a,)).fetchone() == (205,)
    assert db.execute("SELECT text FROM assistant_messages WHERE thread_id=? ORDER BY id DESC LIMIT -1 OFFSET ?", (a, 12)).fetchall()[0] == ("A 192",)
    assert db.execute("SELECT text FROM assistant_messages WHERE thread_id=?", (b,)).fetchall() == [("B secret",)]
    db.execute("DELETE FROM assistant_threads WHERE id=?", (a,))
    assert db.execute("SELECT COUNT(*) FROM assistant_messages WHERE thread_id=?", (a,)).fetchone() == (0,)
    assert db.execute("SELECT COUNT(*) FROM assistant_messages WHERE thread_id=?", (b,)).fetchone() == (1,)
    assert db.execute("SELECT title FROM memory").fetchone() == ("shared fact",)
    assert db.execute("PRAGMA foreign_key_check").fetchall() == []
    db.close()
print("Migration SQL, empty legacy database, 205-message retention, thread isolation, deletion cascade and shared memory: PASS")

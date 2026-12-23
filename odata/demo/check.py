"""Integration checks and source-side benchmark. Python standard library only."""
import argparse
import json
import time
from decimal import Decimal
from pathlib import Path
from urllib.request import Request, urlopen

TRINO = "http://localhost:18080"
MOCK = "http://localhost:18081"
HEADERS = {"X-Trino-User": "odata-demo", "X-Trino-Source": "odata-validation"}


def get_json(request):
    with urlopen(request, timeout=30) as response:
        return json.load(response)


def sql(statement):
    response = get_json(Request(TRINO + "/v1/statement", data=statement.encode(), headers=HEADERS))
    rows = []
    deadline = time.monotonic() + 180
    while True:
        if "error" in response:
            raise RuntimeError(response["error"]["message"])
        rows.extend(response.get("data", []))
        if "nextUri" not in response:
            return rows
        if time.monotonic() >= deadline:
            raise TimeoutError("Trino query did not finish")
        response = get_json(Request(response["nextUri"], headers=HEADERS))


def ready():
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        try:
            if not get_json(TRINO + "/v1/info")["starting"]:
                return
        except (OSError, KeyError):
            pass
        time.sleep(1)
    raise TimeoutError("Trino did not start")


def benchmark(trials):
    statement = ("SELECT entry_no, amount FROM {}.finance.ledger_entries "
                 "WHERE entry_no BETWEEN 5001 AND 7500 ORDER BY entry_no")
    for catalog in ("pages", "baseline"):
        sql(statement.format(catalog))
    measurements = []
    for trial in range(trials):
        current = {}
        order = ("pages", "baseline") if trial % 2 == 0 else ("baseline", "pages")
        for catalog in order:
            before = get_json(MOCK + "/stats")
            start = time.perf_counter()
            rows = sql(statement.format(catalog))
            duration = time.perf_counter() - start
            after = get_json(MOCK + "/stats")
            current[catalog] = (rows, {
                "seconds": round(duration, 4),
                **{metric: after[metric] - before[metric] for metric in after},
            })
        enabled, disabled = current["pages"], current["baseline"]
        assert enabled[0] == disabled[0] and len(enabled[0]) == 2500
        assert enabled[1]["source_records"] == 2500 and disabled[1]["source_records"] == 100000
        assert enabled[1]["bytes_transferred"] < disabled[1]["bytes_transferred"]
        measurements.append({"pushdown_enabled": enabled[1], "pushdown_disabled": disabled[1],
                             "rows_equal": True, "sql_rows": len(enabled[0])})
    return {"query": statement.format("<catalog>"), "trials": measurements}


def check():
    assert ["finance"] in sql("SHOW SCHEMAS FROM pages")
    assert ["ledger_entries"] in sql("SHOW TABLES FROM pages.finance")
    assert any(row[:2] == ["amount", "decimal(18,2)"]
               for row in sql("DESCRIBE pages.finance.ledger_entries"))
    assert sql("SELECT count(*) FROM protected.finance.accounts") == [[250]]
    assert sql("SELECT count(*) FROM pages.finance.vendors") == [[500]]
    assert sql("SELECT count(*) FROM pages.finance.departments") == [[20]]
    counts = sql("SELECT count(*), count(vendor_no), sum(amount) FROM pages.finance.ledger_entries")[0]
    assert counts[:2] == [100000, 90910]
    expected_cents = sum((n * 173) % 2000000 - 650000 for n in range(1, 100001))
    assert Decimal(counts[2]) == Decimal(expected_cents).scaleb(-2)
    assert sql("SELECT count(*) FROM (SELECT entry_no FROM pages.finance.ledger_entries LIMIT 7)") == [[7]]
    assert sql("SELECT count(*) FROM (SELECT entry_no FROM pages.finance.ledger_entries "
               "WHERE description LIKE '%999%' LIMIT 7)") == [[7]]
    clauses = [
        "posting_date >= DATE '2024-01-01' AND posting_date < DATE '2024-02-01' AND amount > DECIMAL '250.25'",
        "entry_no > 8000 AND entry_no <= 9500 AND description LIKE '%17%' AND vendor_no IS NOT NULL",
        "vendor_no IS NULL OR amount = DECIMAL '-6498.27'",
        "entry_no = 1 AND amount = DECIMAL '-6498.27'",
    ]
    for clause in clauses:
        query = "SELECT entry_no, amount FROM {}.finance.ledger_entries WHERE " + clause + " ORDER BY entry_no"
        assert sql(query.format("pages")) == sql(query.format("baseline")), clause
    query = ("SELECT entry_no, amount FROM {}.finance.ledger_entries "
             "WHERE entry_no BETWEEN 5001 AND 7500 AND amount > 0 ORDER BY entry_no LIMIT 25")
    assert sql(query.format("protected")) == sql(query.format("baseline"))
    join = sql("SELECT d.region, count(*) FROM pages.finance.ledger_entries l "
               "JOIN reference.public.departments d USING (department_code) "
               "WHERE entry_no BETWEEN 5001 AND 7500 GROUP BY 1 ORDER BY 1")
    assert len(join) == 4 and sum(row[1] for row in join) == 2500


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--trials", type=int, default=3)
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parents[1] / "benchmark-result.json")
    args = parser.parse_args()
    if args.trials < 1:
        parser.error("--trials must be positive")
    ready()
    check()
    report = benchmark(args.trials)
    args.output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(f"Integration checks passed. Benchmark results saved to {args.output}")

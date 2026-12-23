# Local integration and benchmark results

Run on December 23, 2026 with Trino 484 and Java 25.0.5.1 in Podman 6.2.0 on Windows with a WSL 2 Linux VM. The mock used 1,000 records per page and no injected errors.

```sql
SELECT entry_no, amount
FROM <catalog>.finance.ledger_entries
WHERE entry_no BETWEEN 5001 AND 7500
ORDER BY entry_no;
```

The [test script](../demo/check.py) warmed each catalog once and alternated execution order across three measured pairs. Elapsed time is measured by the client through receipt of the full SQL result. The mock counts collection requests and successful response-body bytes, including JSON framing and continuation links. Metadata and token requests are outside these totals.

| Trial | Pushdown | Seconds | HTTP requests | Source records | Body bytes | Continuation requests | SQL rows |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | Enabled | 10.2360 | 3 | 2,500 | 90,313 | 2 | 2,500 |
| 1 | Disabled | 28.5687 | 100 | 100,000 | 16,902,468 | 99 | 2,500 |
| 2 | Enabled | 10.2356 | 3 | 2,500 | 90,313 | 2 | 2,500 |
| 2 | Disabled | 26.2489 | 100 | 100,000 | 16,902,468 | 99 | 2,500 |
| 3 | Enabled | 10.2323 | 3 | 2,500 | 90,313 | 2 | 2,500 |
| 3 | Disabled | 26.1809 | 100 | 100,000 | 16,902,468 | 99 | 2,500 |

The ordered results were identical in all three pairs. Pushdown reduced source records from 100,000 to 2,500 and response bytes by 99.47%. Median client wall time was 10.24 seconds with pushdown and 26.25 seconds without it. These timings describe the synthetic stack and its local client and server costs.

## Integration checks

The Compose run passed schema, table and column discovery, OAuth-protected Page reads, full-ledger pagination, exact decimal aggregation, null handling, limit behavior, predicate and projection equivalence, and the PostgreSQL department join. A separate Trino probe confirmed that CREATE TABLE is unsupported. Ten connector JUnit tests passed. The [implementation status](../IMPLEMENTATION_STATUS.md) records the standalone validator and Java 25 API regression checks.

Re-run with `python odata/demo/check.py --trials 3` from the repository root. Run it without other clients querying the mock during measurement so its source counters belong to the benchmark.

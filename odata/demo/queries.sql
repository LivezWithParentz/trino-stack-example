SHOW SCHEMAS FROM pages;
SHOW TABLES FROM pages.finance;
DESCRIBE pages.finance.ledger_entries;
SELECT entry_no, posting_date, amount FROM pages.finance.ledger_entries LIMIT 5;
EXPLAIN SELECT entry_no, amount FROM pages.finance.ledger_entries WHERE entry_no BETWEEN 5001 AND 7500;
SELECT count(*), sum(amount) FROM pages.finance.ledger_entries;
SELECT count(*) FROM protected.finance.accounts;
SELECT d.region, count(*) AS entries, sum(l.amount) AS net
FROM pages.finance.ledger_entries l
JOIN reference.public.departments d USING (department_code)
WHERE l.entry_no BETWEEN 5001 AND 7500
GROUP BY d.region ORDER BY d.region;

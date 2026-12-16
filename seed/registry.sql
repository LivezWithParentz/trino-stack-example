\set ON_ERROR_STOP on
\getenv reader_password READER_PASSWORD
BEGIN;
CREATE TABLE operators (operator_id integer PRIMARY KEY, operator_name text);
CREATE TABLE permits (permit_id integer PRIMARY KEY, well_id integer NOT NULL, permit_status text);
INSERT INTO operators VALUES
    (10, 'Synthetic North Energy'),
    (20, 'Synthetic Juniper Resources'),
    (30, NULL);
INSERT INTO permits VALUES (501, 1, 'Issued'), (502, 2, 'Pending'), (503, 3, NULL);
CREATE ROLE trino_reader LOGIN PASSWORD :'reader_password';
GRANT USAGE ON SCHEMA public TO trino_reader;
GRANT SELECT ON operators, permits TO trino_reader;
COMMIT;


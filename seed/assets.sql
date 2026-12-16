\set ON_ERROR_STOP on
\getenv reader_password READER_PASSWORD
BEGIN;
CREATE TABLE wells (well_id integer PRIMARY KEY, well_name text NOT NULL, operator_id integer, status text);
CREATE TABLE facilities (facility_id integer PRIMARY KEY, facility_name text NOT NULL, operator_id integer);
INSERT INTO wells VALUES
    (1, 'North Fork 01', 10, 'Active'),
    (2, 'Juniper 02', 20, 'Suspended'),
    (3, 'Cedar Flats 03', 10, 'Active'),
    (4, 'Granite 04', 99, NULL),
    (5, 'Moraine 05', NULL, 'Active');
INSERT INTO facilities VALUES
    (101, 'North Fork Battery', 10),
    (102, 'Juniper Compressor', 20),
    (103, 'Birch Meter Station', 99);
CREATE ROLE trino_reader LOGIN PASSWORD :'reader_password';
GRANT USAGE ON SCHEMA public TO trino_reader;
GRANT SELECT ON wells, facilities TO trino_reader;
COMMIT;


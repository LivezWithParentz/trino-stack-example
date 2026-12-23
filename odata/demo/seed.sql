CREATE TABLE departments (department_code varchar(3) PRIMARY KEY, region text NOT NULL);
INSERT INTO departments SELECT 'D' || lpad(i::text, 2, '0'),
    (ARRAY['North','South','East','West'])[(i-1)%4+1] FROM generate_series(1,20) AS i;
CREATE ROLE demo_reader LOGIN PASSWORD 'local-query-only';
GRANT CONNECT ON DATABASE reference TO demo_reader;
GRANT USAGE ON SCHEMA public TO demo_reader;
GRANT SELECT ON public.departments TO demo_reader;

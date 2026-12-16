CREATE SCHEMA IF NOT EXISTS virtual.api_publish;

CREATE OR REPLACE VIEW virtual.api_publish.wells SECURITY INVOKER AS
SELECT w.well_id AS id, w.well_name, w.status, o.operator_name
FROM assets.public.wells w
LEFT JOIN registry.public.operators o ON w.operator_id = o.operator_id;


CREATE SCHEMA IF NOT EXISTS virtual.workbench;

CREATE OR REPLACE VIEW virtual.api_publish.facilities SECURITY INVOKER AS
SELECT f.facility_id AS id, f.facility_name, o.operator_name
FROM assets.public.facilities f
LEFT JOIN registry.public.operators o ON f.operator_id = o.operator_id;


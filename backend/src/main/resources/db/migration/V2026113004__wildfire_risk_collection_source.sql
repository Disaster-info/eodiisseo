-- A forecast feed is stored as raw observations and is never normalized into disaster incidents.
INSERT INTO data_source(source_id,name,source_kind,endpoint_key,collection_interval_minutes,active)
VALUES ('20000000-0000-0000-0000-000000000006','산림청 국립산림과학원 산불위험예보','WEATHER','FOREST_WILDFIRE_RISK',180,false)
ON CONFLICT(endpoint_key) DO NOTHING;

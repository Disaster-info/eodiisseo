INSERT INTO data_source(source_id,name,source_kind,endpoint_key,collection_interval_minutes,active)
VALUES ('20000000-0000-0000-0000-000000000010','기상청 API허브 특보구역','WEATHER','KMA_HUB_REGION',1440,false)
ON CONFLICT(endpoint_key) DO NOTHING;

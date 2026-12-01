INSERT INTO data_source(source_id,name,source_kind,endpoint_key,collection_interval_minutes,active)
VALUES
 ('20000000-0000-0000-0000-000000000007','행정안전부 지진겸용 임시주거시설','SHELTER','SAFETYDATA_EARTHQUAKE_HOUSING',1440,false),
 ('20000000-0000-0000-0000-000000000008','행정안전부 이재민 임시주거시설','SHELTER','SAFETYDATA_VICTIM_HOUSING',1440,false),
 ('20000000-0000-0000-0000-000000000009','행정안전부 민방위대피시설','SHELTER','CIVIL_SHELTER',1440,false)
ON CONFLICT(endpoint_key) DO NOTHING;

insert into guidance_collection_source(source_key,source_url,agency_name,title,hazard,method)
select source_key || '_' || c.code,
       'https://www.safetydata.go.kr/V2/api/DSSP-IF-20588?safety_cate=' || c.code,
       agency_name,c.title,c.hazard,'MOIS_API'
from guidance_collection_source
cross join (values ('01002','홍수 국민행동요령','HEAVY_RAIN'),
                   ('01003','호우 국민행동요령','HEAVY_RAIN'),
                   ('01011','지진 국민행동요령','EARTHQUAKE')) c(code,title,hazard)
where source_key='MOIS_NATURAL_GUIDANCE_API';

create table guidance_api_normalized_row (
    source_key varchar(80) not null,
    snapshot_sha256 char(64) not null,
    row_sha256 char(64) not null,
    subcategory_code text,
    subcategory_title text,
    guidance_text text,
    content_url text,
    review_status text not null default 'RIGHTS_REVIEW_PENDING'
        check (review_status='RIGHTS_REVIEW_PENDING'),
    primary key(source_key,snapshot_sha256,row_sha256),
    foreign key(source_key,snapshot_sha256) references guidance_api_snapshot
);

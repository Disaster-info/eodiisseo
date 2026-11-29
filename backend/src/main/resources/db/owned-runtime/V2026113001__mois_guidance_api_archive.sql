alter table guidance_collection_source drop constraint guidance_collection_source_method_check;
alter table guidance_collection_source add check (method in ('HTML','API_PENDING','MOIS_API'));
update guidance_collection_source set method='MOIS_API'
where source_key='MOIS_NATURAL_GUIDANCE_API' and method='API_PENDING';

create table guidance_api_daily_usage (
    source_key varchar(80) not null references guidance_collection_source,
    korea_day date not null,
    calls integer not null check(calls>0),
    primary key(source_key,korea_day)
);
create table guidance_api_snapshot (
    source_key varchar(80) not null references guidance_collection_source,
    snapshot_sha256 char(64) not null,
    row_count integer not null check(row_count>=0),
    captured_at timestamptz not null,
    primary key(source_key,snapshot_sha256)
);
create table guidance_api_snapshot_page (
    source_key varchar(80) not null,
    snapshot_sha256 char(64) not null,
    page_no integer not null check(page_no>0),
    raw_sha256 char(64) not null,
    primary key(source_key,snapshot_sha256,page_no),
    foreign key(source_key,snapshot_sha256) references guidance_api_snapshot,
    foreign key(source_key,raw_sha256) references guidance_collection_raw
);

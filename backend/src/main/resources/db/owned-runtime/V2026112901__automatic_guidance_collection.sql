create table guidance_collection_source (
    source_key varchar(80) primary key,
    source_url text not null unique,
    agency_name varchar(100) not null,
    title varchar(255) not null,
    hazard varchar(30) not null check (hazard in ('EARTHQUAKE','HEAVY_RAIN','WILDFIRE')),
    method varchar(20) not null check (method in ('HTML','API_PENDING')),
    body_element_id varchar(100),
    rights_evidence text,
    rights_valid_until timestamptz,
    enabled boolean not null default false,
    interval_seconds integer not null default 86400 check (interval_seconds between 60 and 2592000),
    retention_days integer not null default 30 check (retention_days between 1 and 90),
    last_attempt_at timestamptz,
    last_success_at timestamptz,
    next_attempt_at timestamptz not null default now(),
    consecutive_failures integer not null default 0,
    attempt_token uuid,
    last_status varchar(40),
    last_error varchar(40),
    etag varchar(512),
    last_modified varchar(128),
    current_resource_id uuid references official_resource,
    body_sha256 char(64),
    last_raw_sha256 char(64),
    documents_collected integer not null default 0,
    new_paragraphs integer not null default 0,
    removed_paragraphs integer not null default 0
);

insert into guidance_collection_source(source_key,source_url,agency_name,title,hazard,method,body_element_id) values
 ('SAFEKOREA_EARTHQUAKE','https://www.safekorea.go.kr/safekorea-kor/acts/nacts/action-guide.do?menuSn=4&category=earthQuake','행정안전부','지진 국민행동요령','EARTHQUAKE','HTML','content_area'),
 ('SAFEKOREA_HEAVY_RAIN','https://www.safekorea.go.kr/safekorea-kor/acts/nacts/action-guide.do?menuSn=4&category=heavyRain','행정안전부','호우 국민행동요령','HEAVY_RAIN','HTML','content_area'),
 ('SAFEKOREA_WILDFIRE','https://www.safekorea.go.kr/safekorea-kor/acts/nacts/action-guide.do?menuSn=4&category=forestFires','행정안전부','산불 국민행동요령','WILDFIRE','HTML','content_area'),
 ('MOIS_NATURAL_GUIDANCE_API','https://www.data.go.kr/data/15139401/openapi.do','행정안전부','자연재난 국민행동요령 API','EARTHQUAKE','API_PENDING',null);

create table guidance_collection_raw (
    source_key varchar(80) not null references guidance_collection_source,
    raw_sha256 char(64) not null,
    raw_body bytea not null,
    first_seen_at timestamptz not null,
    primary key (source_key,raw_sha256)
);

create table guidance_collection_revision (
    resource_id uuid primary key references official_resource,
    source_key varchar(80) not null references guidance_collection_source,
    raw_sha256 char(64) not null,
    body_sha256 char(64) not null,
    previous_resource_id uuid references official_resource,
    new_ordinals jsonb not null,
    removed_ordinals jsonb not null,
    foreign key (source_key,raw_sha256) references guidance_collection_raw
);

-- Identical raw bytes may legitimately return after another automatic revision.
alter table owned_resource_import add column automatic boolean not null default false;
alter table owned_resource_import drop constraint owned_resource_import_source_url_content_sha256_key;
create unique index owned_resource_manual_raw_unique on owned_resource_import(source_url,content_sha256) where not automatic;

-- A reviewer selects exact paragraph hashes, source locators and required context for an approved revision.
create table guidance_collection_group_review (
    group_id uuid primary key,
    resource_id uuid not null references guidance_collection_revision,
    body_sha256 char(64) not null,
    section_path jsonb not null,
    paragraphs jsonb not null,
    reviewed_by text not null check (btrim(reviewed_by) <> ''),
    reviewed_at timestamptz not null,
    valid_until timestamptz not null check (valid_until > reviewed_at),
    revoked_at timestamptz,
    plan_error varchar(40)
);

create table guidance_collection_plan_binding (
    group_id uuid primary key references guidance_collection_group_review,
    manifest_hash char(64) not null,
    review_snapshot jsonb not null
);

create view guidance_collection_revision_status as
select r.resource_id,r.source_key,r.body_sha256,r.raw_sha256,r.previous_resource_id,
       i.fetched_at,i.expires_at,i.superseded_at,a.valid_until as review_valid_until,
       case
           when s.current_resource_id is distinct from r.resource_id or i.superseded_at is not null then 'SUPERSEDED'
           when not s.enabled or i.expires_at<=now() then 'INACTIVE'
           when s.rights_evidence is null or trim(s.rights_evidence)='' or
                s.rights_valid_until is null or s.rights_valid_until<=now() then 'PENDING_RIGHTS'
           when a.resource_id is null or a.revoked_at is not null or a.reviewed_at>now() or
                a.valid_until<=now() or not a.approved_public_ai_evidence or not a.injection_reviewed
                then 'PENDING_DOCUMENT_REVIEW'
           else 'DOCUMENT_REVIEWED'
       end as review_status
from guidance_collection_revision r
join guidance_collection_source s using(source_key)
join owned_resource_import i on i.resource_id=r.resource_id
left join ai_resource_review a on a.resource_id=r.resource_id;

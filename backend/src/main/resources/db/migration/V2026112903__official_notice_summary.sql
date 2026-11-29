create view collection_notice_summary_input as
select r.record_id,v.revision_no,s.endpoint_key,s.name as organization,r.collected_at,
       v.payload,d.bulletin,d.warning_codes,
       case when d.record_id is null then '' else
           encode(sha256(convert_to(jsonb_build_array(d.bulletin,d.warning_codes)::text,'UTF8')),'hex')
       end as detail_hash,
       case when s.endpoint_key='KMA_EARTHQUAKE' then 'NOT_APPLICABLE'
            when d.record_id is null then 'PENDING'
            when d.bulletin is null and d.warning_codes='[]'::jsonb then 'NO_EXACT_MATCH'
            else 'AVAILABLE' end as detail_status
from collection_raw_record r
join data_source s using(source_id)
join lateral (
    select revision_no,payload,content_hash from collection_raw_revision
    where record_id=r.record_id order by revision_no desc limit 1
) v on v.content_hash=r.content_hash
left join collection_warning_detail d on d.record_id=r.record_id and d.revision_no=v.revision_no
where s.endpoint_key in ('KMA_EARTHQUAKE','KMA_WARNING');

create table collection_notice_summary (
    record_id uuid not null,
    revision_no integer not null,
    detail_hash varchar(64) not null check (detail_hash='' or detail_hash ~ '^[a-f0-9]{64}$'),
    state varchar(20) not null check (state in ('PENDING','RUNNING','RETRY','COMPLETED','FAILED')),
    attempts integer not null default 0,
    due_at timestamptz not null,
    lease_token uuid,
    lease_until timestamptz,
    summary_text text,
    answer_type varchar(10) check (answer_type in ('AI','FALLBACK')),
    model_name varchar(100),
    generated_at timestamptz,
    error_code varchar(40),
    primary key(record_id,revision_no,detail_hash),
    foreign key(record_id,revision_no) references collection_raw_revision(record_id,revision_no)
);
create index collection_notice_summary_due on collection_notice_summary(due_at) where state in ('PENDING','RUNNING','RETRY');

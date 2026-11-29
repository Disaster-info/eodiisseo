create table collection_public_call_usage (
    quota_scope varchar(40) not null,
    korea_day date not null,
    calls integer not null check (calls>0),
    operations jsonb not null,
    primary key (quota_scope,korea_day)
);
create table collection_notice_window (
    run_id uuid primary key references collection_run,
    from_day date not null,
    to_day date not null,
    check (from_day<=to_day)
);
create table collection_warning_detail (
    record_id uuid not null,
    revision_no integer not null,
    bulletin jsonb,
    warning_codes jsonb not null,
    fetched_at timestamptz not null,
    primary key (record_id,revision_no),
    foreign key (record_id,revision_no) references collection_raw_revision(record_id,revision_no)
);
create index collection_raw_notice_issued on collection_raw_record(source_id,(payload->>'tmFc') desc,record_id desc);

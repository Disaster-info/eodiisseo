create table collection_wildfire_region_receipt (
    run_id uuid not null references collection_run,
    region_code char(5) not null check (region_code ~ '^[0-9]{5}$'),
    primary key(run_id,region_code)
);

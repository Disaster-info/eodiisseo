-- The first successful snapshot after activation establishes the per-source alert boundary.
CREATE TABLE collection_announcement_alert_baseline (
    source_id uuid PRIMARY KEY REFERENCES data_source(source_id),
    initialized_at timestamptz NOT NULL
);

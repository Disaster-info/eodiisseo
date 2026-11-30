-- Intake is separate from the incident-based FCM queue. Unknown audience mappings stay held.
CREATE TABLE collection_announcement_alert_candidate (
    record_id uuid PRIMARY KEY,
    revision_no integer NOT NULL CHECK (revision_no = 1),
    run_id uuid NOT NULL REFERENCES collection_run(run_id) ON DELETE CASCADE,
    published_at timestamptz NOT NULL,
    detected_at timestamptz NOT NULL,
    hold_reason varchar(40) NOT NULL CHECK (hold_reason = 'RECIPIENT_MAPPING_UNVERIFIED'),
    FOREIGN KEY (record_id, revision_no) REFERENCES collection_raw_revision(record_id, revision_no) ON DELETE CASCADE
);

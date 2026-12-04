CREATE TABLE document_access (
    document_id uuid NOT NULL REFERENCES document (id),
    subject_id text NOT NULL,
    permission text NOT NULL CHECK (permission IN ('READ', 'EDIT', 'SIGN', 'VERIFY')),
    PRIMARY KEY (document_id, subject_id, permission)
);

CREATE INDEX document_access_subject_idx ON document_access (subject_id, permission, document_id);

CREATE TABLE audit_event (
    id uuid PRIMARY KEY,
    document_id uuid,
    version_id uuid,
    actor_id text NOT NULL,
    action text NOT NULL,
    result text NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT now(),
    correlation_id uuid NOT NULL,
    CHECK (version_id IS NULL OR document_id IS NOT NULL),
    FOREIGN KEY (document_id) REFERENCES document (id),
    FOREIGN KEY (document_id, version_id) REFERENCES document_version (document_id, id)
);

CREATE INDEX audit_event_document_idx ON audit_event (document_id, occurred_at DESC);
CREATE INDEX audit_event_correlation_idx ON audit_event (correlation_id);

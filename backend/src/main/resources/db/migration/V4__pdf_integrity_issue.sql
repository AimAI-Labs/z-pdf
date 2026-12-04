CREATE TABLE pdf_integrity_issue (
    file_key uuid PRIMARY KEY REFERENCES document_version (file_key),
    detected_at timestamptz NOT NULL DEFAULT now(),
    correlation_id uuid NOT NULL
);

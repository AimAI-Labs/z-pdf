CREATE TABLE template_revision (
    template_key text NOT NULL,
    revision text NOT NULL,
    mapping jsonb NOT NULL,
    status text NOT NULL CHECK (status IN ('DRAFT', 'APPROVED', 'RETIRED')),
    PRIMARY KEY (template_key, revision)
);

CREATE TABLE document (
    id uuid PRIMARY KEY,
    name text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 240),
    owner_id text NOT NULL,
    current_version_id uuid NOT NULL,
    next_version_no integer NOT NULL CHECK (next_version_no >= 2),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE document_version (
    id uuid PRIMARY KEY,
    document_id uuid NOT NULL REFERENCES document (id),
    version_no integer NOT NULL CHECK (version_no > 0),
    parent_version_id uuid,
    kind text NOT NULL CHECK (kind IN ('ORIGINAL', 'EDITED', 'SIGNED')),
    file_key uuid NOT NULL UNIQUE,
    sha256 bytea NOT NULL CHECK (octet_length(sha256) = 32),
    byte_length bigint NOT NULL CHECK (byte_length > 0),
    page_count integer NOT NULL CHECK (page_count > 0),
    format text NOT NULL CHECK (format IN ('ACROFORM', 'XFA', 'HYBRID_XFA', 'PLAIN')),
    has_signature boolean NOT NULL,
    template_key text,
    template_revision text,
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (document_id, id),
    UNIQUE (document_id, version_no),
    FOREIGN KEY (document_id, parent_version_id) REFERENCES document_version (document_id, id),
    FOREIGN KEY (template_key, template_revision) REFERENCES template_revision MATCH FULL,
    CHECK (
        (kind = 'ORIGINAL' AND parent_version_id IS NULL AND version_no = 1)
        OR (kind IN ('EDITED', 'SIGNED') AND parent_version_id IS NOT NULL AND version_no > 1)
    ),
    CHECK (kind <> 'SIGNED' OR has_signature),
    CHECK (id <> parent_version_id)
);

ALTER TABLE document ADD CONSTRAINT document_current_version_fk
    FOREIGN KEY (id, current_version_id) REFERENCES document_version (document_id, id)
    DEFERRABLE INITIALLY DEFERRED;

CREATE INDEX document_created_idx ON document (created_at DESC, id DESC);

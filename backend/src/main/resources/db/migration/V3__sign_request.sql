CREATE TABLE sign_request (
    id uuid PRIMARY KEY,
    document_id uuid NOT NULL REFERENCES document (id),
    input_version_id uuid NOT NULL,
    input_sha256 bytea NOT NULL CHECK (octet_length(input_sha256) = 32),
    actor_id text NOT NULL,
    request_key text NOT NULL CHECK (char_length(request_key) BETWEEN 1 AND 128),
    input_fingerprint bytea NOT NULL CHECK (octet_length(input_fingerprint) = 32),
    state text NOT NULL CHECK (state IN (
        'REQUESTED', 'DISPATCHING', 'PENDING', 'UNKNOWN', 'VERIFYING', 'QUARANTINED', 'SUCCEEDED', 'FAILED'
    )),
    state_version bigint NOT NULL DEFAULT 0 CHECK (state_version >= 0),
    provider_ref text,
    provider_key text NOT NULL,
    placement_page integer,
    placement_rect double precision[],
    next_check_at timestamptz,
    claimed_until timestamptz,
    result_version_id uuid,
    candidate_file_key uuid UNIQUE,
    candidate_sha256 bytea CHECK (octet_length(candidate_sha256) = 32),
    candidate_byte_length bigint CHECK (candidate_byte_length > 0),
    code text,
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (document_id, request_key),
    FOREIGN KEY (document_id, input_version_id) REFERENCES document_version (document_id, id),
    FOREIGN KEY (document_id, result_version_id) REFERENCES document_version (document_id, id),
    CHECK ((state = 'SUCCEEDED') = (result_version_id IS NOT NULL)),
    CHECK ((placement_page IS NULL AND placement_rect IS NULL)
        OR (placement_page IS NOT NULL AND placement_page >= 0 AND placement_rect IS NOT NULL
            AND cardinality(placement_rect) = 4)),
    CHECK ((candidate_file_key IS NULL AND candidate_sha256 IS NULL AND candidate_byte_length IS NULL)
        OR (candidate_file_key IS NOT NULL AND candidate_sha256 IS NOT NULL AND candidate_byte_length IS NOT NULL))
);

CREATE UNIQUE INDEX sign_request_document_active_idx ON sign_request (document_id)
    WHERE state IN ('REQUESTED', 'DISPATCHING', 'PENDING', 'UNKNOWN', 'VERIFYING', 'QUARANTINED');
CREATE INDEX sign_request_due_idx ON sign_request (state, next_check_at);
CREATE INDEX sign_request_claim_idx ON sign_request (claimed_until) WHERE state = 'DISPATCHING';

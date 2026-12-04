CREATE TABLE sign_review_evidence (
    id uuid PRIMARY KEY,
    request_id uuid NOT NULL REFERENCES sign_request (id),
    reviewer_id text NOT NULL,
    action text NOT NULL CHECK (action IN ('RECHECK', 'KEEP_FROZEN')),
    evidence_reference text NOT NULL CHECK (char_length(evidence_reference) BETWEEN 1 AND 80),
    correlation_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX sign_review_request_idx ON sign_review_evidence (request_id, occurred_at DESC);

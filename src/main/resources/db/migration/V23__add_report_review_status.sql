ALTER TABLE brew_market.trade_reports
    ADD COLUMN review_status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CHECK (review_status IN ('PENDING', 'NEEDS_ACTION', 'CLOSED')),
    ADD COLUMN reviewed_by BIGINT REFERENCES brew_market.users(id) ON DELETE SET NULL,
    ADD COLUMN reviewed_at TIMESTAMPTZ,
    ADD CONSTRAINT trade_reports_review_timestamp_check
        CHECK ((review_status = 'PENDING') = (reviewed_at IS NULL));

CREATE INDEX trade_reports_review_queue_idx
    ON brew_market.trade_reports (review_status, created_at DESC, id DESC);

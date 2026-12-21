ALTER TABLE brew_market.trade_reports
    DROP CONSTRAINT trade_reports_review_status_check,
    ADD CONSTRAINT trade_reports_review_status_check
        CHECK (review_status IN ('PENDING', 'NEEDS_ACTION', 'CLOSED', 'RESOLVED')),
    ADD COLUMN resolved_by BIGINT REFERENCES brew_market.users(id) ON DELETE SET NULL,
    ADD COLUMN resolved_at TIMESTAMPTZ,
    ADD CONSTRAINT trade_reports_resolution_timestamp_check
        CHECK ((review_status = 'RESOLVED') = (resolved_at IS NOT NULL));

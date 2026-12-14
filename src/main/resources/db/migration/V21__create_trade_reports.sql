CREATE TABLE brew_market.trade_reports (
    reporter_id BIGINT NOT NULL REFERENCES brew_market.users(id) ON DELETE CASCADE,
    target_type VARCHAR(4) NOT NULL CHECK (target_type IN ('POST', 'ROOM')),
    target_id BIGINT NOT NULL CHECK (target_id > 0),
    reason VARCHAR(20) NOT NULL CHECK (reason IN ('FRAUD', 'ABUSE', 'PROHIBITED_ITEM', 'SPAM', 'OTHER')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (reporter_id, target_type, target_id)
);

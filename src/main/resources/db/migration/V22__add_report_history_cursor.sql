ALTER TABLE brew_market.trade_reports
    ADD COLUMN id BIGINT GENERATED ALWAYS AS IDENTITY UNIQUE;

CREATE INDEX trade_reports_history_idx
    ON brew_market.trade_reports (reporter_id, created_at DESC, id DESC);

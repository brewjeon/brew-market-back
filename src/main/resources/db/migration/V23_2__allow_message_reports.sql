ALTER TABLE brew_market.trade_reports
    DROP CONSTRAINT trade_reports_target_type_check,
    ALTER COLUMN target_type TYPE VARCHAR(7),
    ADD CONSTRAINT trade_reports_target_type_check CHECK (target_type IN ('POST', 'ROOM', 'MESSAGE'));

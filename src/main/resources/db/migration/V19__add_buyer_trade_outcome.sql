ALTER TABLE brew_market.inquiry_rooms
    ADD COLUMN buyer_trade_outcome VARCHAR(20),
    ADD CONSTRAINT inquiry_rooms_buyer_trade_outcome_check
        CHECK (buyer_trade_outcome IN ('TRADED', 'NOT_TRADED'));

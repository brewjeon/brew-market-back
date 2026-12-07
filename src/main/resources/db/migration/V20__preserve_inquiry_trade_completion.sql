ALTER TABLE brew_market.inquiry_rooms
    ADD COLUMN trade_completed_here BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE brew_market.inquiry_rooms AS room
SET trade_completed_here = TRUE
WHERE EXISTS (
    SELECT 1
    FROM brew_market.posts AS post
    WHERE post.id = room.post_id
      AND post.reservation_room_id = room.id
      AND post.status = 'COMPLETED'
)
OR room.buyer_trade_outcome IS NOT NULL
OR (room.post_id IS NULL AND EXISTS (
    SELECT 1
    FROM brew_market.inquiry_messages AS message
    WHERE message.room_id = room.id
      AND message.sender_id = room.seller_id
      AND message.kind = 'SYSTEM'
      AND message.content = '판매자가 거래를 완료했습니다.'
));

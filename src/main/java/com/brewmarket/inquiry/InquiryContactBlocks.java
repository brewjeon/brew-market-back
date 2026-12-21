package com.brewmarket.inquiry;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class InquiryContactBlocks {
    static class ContactBlockedException extends RuntimeException {
        ContactBlockedException() {
            super("이 상대와 새 메시지를 주고받을 수 없습니다.");
        }
    }

    private final JdbcClient jdbc;

    InquiryContactBlocks(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    InquiryService.ContactState state(long viewerId, long peerId) {
        var blockers = jdbc.sql("""
                SELECT blocker_id
                FROM brew_market.member_contact_blocks
                WHERE (blocker_id, blocked_id) IN ((:viewer, :peer), (:peer, :viewer))
                """)
                .param("viewer", viewerId)
                .param("peer", peerId)
                .query(Long.class)
                .list();
        return new InquiryService.ContactState(blockers.contains(viewerId), blockers.isEmpty());
    }

    void requireCanSend(long senderId, long peerId) {
        lockPair(senderId, peerId);
        if (!state(senderId, peerId).canSend()) {
            throw new ContactBlockedException();
        }
    }

    boolean change(long viewerId, long peerId, boolean blocked) {
        lockPair(viewerId, peerId);
        String sql = blocked ? """
                INSERT INTO brew_market.member_contact_blocks (blocker_id, blocked_id)
                VALUES (:viewer, :peer)
                ON CONFLICT (blocker_id, blocked_id) DO NOTHING
                """ : """
                DELETE FROM brew_market.member_contact_blocks
                WHERE blocker_id = :viewer AND blocked_id = :peer
                """;
        return jdbc.sql(sql).param("viewer", viewerId).param("peer", peerId).update() > 0;
    }

    private void lockPair(long first, long second) {
        // 차단과 메시지 저장의 순서를 방이나 방향에 관계없이 같은 회원 쌍에서 결정한다.
        String key = "member-contact:" + Math.min(first, second) + ":" + Math.max(first, second);
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", key)
                .query((row, index) -> true)
                .single();
    }
}

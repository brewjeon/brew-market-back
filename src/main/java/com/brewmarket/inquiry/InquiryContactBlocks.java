package com.brewmarket.inquiry;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class InquiryContactBlocks {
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

    List<InquiryService.BlockedMember> listBlockedMembers(long viewerId) {
        return jdbc.sql("""
                SELECT u.id, u.nickname
                FROM brew_market.member_contact_blocks b
                JOIN brew_market.users u ON u.id = b.blocked_id
                WHERE b.blocker_id = :viewer
                ORDER BY u.nickname, u.id
                """)
                .param("viewer", viewerId)
                .query((row, index) -> new InquiryService.BlockedMember(row.getString("id"), row.getString("nickname")))
                .list();
    }

    void requireCanSend(long senderId, long peerId) {
        lockPair(senderId, peerId);
        if (!state(senderId, peerId).canSend()) {
            throw new ContactBlockedException();
        }
    }

    // 차단 변경과 같은 잠금을 잡은 뒤 확인해, 호출한 트랜잭션이 끝날 때까지 결과가 유지되게 한다.
    public boolean lockAndCheckBlocked(long memberId, long peerId) {
        lockPair(memberId, peerId);
        return !state(memberId, peerId).canSend();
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

package com.brewmarket.report;

import com.brewmarket.inquiry.InquiryService;
import com.brewmarket.post.PostRepository;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ReportService {
    public enum TargetType { POST, ROOM }
    public enum Reason { FRAUD, ABUSE, PROHIBITED_ITEM, SPAM, OTHER }
    public record ReportEntry(String id, TargetType targetType, String targetId, String title,
                              Reason reason, Instant receivedAt) {}
    public record ReportPage(List<ReportEntry> items, Instant nextBeforeTime, String nextBeforeId) {}

    private static final int PAGE_SIZE = 20;

    private final PostRepository posts;
    private final InquiryService inquiries;
    private final JdbcClient jdbc;

    ReportService(PostRepository posts, InquiryService inquiries, JdbcClient jdbc) {
        this.posts = posts;
        this.inquiries = inquiries;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public ReportPage findMine(long reporterId, Instant beforeTime, Long beforeId) {
        if ((beforeTime == null) != (beforeId == null) || (beforeId != null && beforeId <= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }

        var rows = jdbc.sql("""
                SELECT r.id, r.target_type, r.target_id, COALESCE(p.title, room.post_title) AS title,
                       r.reason, r.created_at
                FROM brew_market.trade_reports r
                LEFT JOIN brew_market.posts p
                    ON r.target_type = 'POST' AND p.id = r.target_id AND p.deleted_at IS NULL
                LEFT JOIN brew_market.inquiry_rooms room
                    ON r.target_type = 'ROOM' AND room.id = r.target_id
                WHERE r.reporter_id = :reporterId
                  AND (:firstPage OR (r.created_at, r.id) < (:beforeTime, :beforeId))
                ORDER BY r.created_at DESC, r.id DESC
                LIMIT :limit
                """)
                .param("reporterId", reporterId)
                .param("firstPage", beforeTime == null)
                .param("beforeTime", beforeTime == null ? null : beforeTime.atOffset(ZoneOffset.UTC),
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .param("beforeId", beforeId, Types.BIGINT)
                .param("limit", PAGE_SIZE + 1)
                .query((rs, row) -> new ReportEntry(rs.getString("id"), TargetType.valueOf(rs.getString("target_type")),
                        rs.getString("target_id"), rs.getString("title"), Reason.valueOf(rs.getString("reason")),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();

        if (rows.size() <= PAGE_SIZE) return new ReportPage(rows, null, null);

        ReportEntry last = rows.get(PAGE_SIZE - 1);
        return new ReportPage(rows.subList(0, PAGE_SIZE), last.receivedAt(), last.id());
    }

    @Transactional
    public void report(long reporterId, TargetType targetType, long targetId, Reason reason) {
        if (targetId <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);

        if (targetType == TargetType.POST) {
            var post = posts.findByIdAndDeletedAtIsNull(targetId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            if (post.getSellerId().equals(reporterId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
        } else {
            inquiries.requireRoomParticipant(targetId, reporterId);
        }

        jdbc.sql("""
                INSERT INTO brew_market.trade_reports (reporter_id, target_type, target_id, reason)
                VALUES (:reporterId, :targetType, :targetId, :reason)
                ON CONFLICT (reporter_id, target_type, target_id) DO NOTHING
                """)
                .param("reporterId", reporterId)
                .param("targetType", targetType.name())
                .param("targetId", targetId)
                .param("reason", reason.name())
                .update();
    }
}

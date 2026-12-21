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
    public enum TargetType { POST, ROOM, MESSAGE }
    public enum Reason { FRAUD, ABUSE, PROHIBITED_ITEM, SPAM, OTHER }
    public enum ReviewStatus { PENDING, NEEDS_ACTION, CLOSED, RESOLVED }
    public record ReportEntry(String id, TargetType targetType, String targetId, String title,
                              Reason reason, Instant receivedAt, ReviewStatus reviewStatus,
                              String reportedMessage) {}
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
        return findPage(reporterId, null, beforeTime, beforeId);
    }

    @Transactional(readOnly = true)
    public ReportPage findReviewQueue(ReviewStatus status, Instant beforeTime, Long beforeId) {
        return findPage(null, status, beforeTime, beforeId);
    }

    private ReportPage findPage(Long reporterId, ReviewStatus status, Instant beforeTime, Long beforeId) {
        if ((beforeTime == null) != (beforeId == null) || (beforeId != null && beforeId <= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }

        String scope = reporterId != null ? "r.reporter_id = :reporterId" : "r.review_status = :reviewStatus";
        var query = jdbc.sql("""
                SELECT r.id, r.target_type, r.target_id, COALESCE(p.title, room.post_title) AS title,
                       r.reason, r.created_at, r.review_status,
                       CASE WHEN :includeMessage THEN m.content END AS reported_message
                FROM brew_market.trade_reports r
                LEFT JOIN brew_market.posts p
                    ON r.target_type = 'POST' AND p.id = r.target_id AND p.deleted_at IS NULL
                LEFT JOIN brew_market.inquiry_messages m
                    ON r.target_type = 'MESSAGE' AND m.id = r.target_id
                LEFT JOIN brew_market.inquiry_rooms room
                    ON room.id = CASE WHEN r.target_type = 'ROOM' THEN r.target_id ELSE m.room_id END
                WHERE
                """ + scope + """

                  AND (:firstPage OR (r.created_at, r.id) < (:beforeTime, :beforeId))
                ORDER BY r.created_at DESC, r.id DESC
                LIMIT :limit
                """)
                .param("includeMessage", reporterId == null)
                .param("firstPage", beforeTime == null)
                .param("beforeTime", beforeTime == null ? null : beforeTime.atOffset(ZoneOffset.UTC),
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .param("beforeId", beforeId, Types.BIGINT)
                .param("limit", PAGE_SIZE + 1);

        var scopedQuery = reporterId != null ? query.param("reporterId", reporterId)
                : query.param("reviewStatus", status.name());
        var rows = scopedQuery
                .query((rs, row) -> new ReportEntry(rs.getString("id"), TargetType.valueOf(rs.getString("target_type")),
                        rs.getString("target_id"), rs.getString("title"), Reason.valueOf(rs.getString("reason")),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        ReviewStatus.valueOf(rs.getString("review_status")), rs.getString("reported_message")))
                .list();

        if (rows.size() <= PAGE_SIZE) return new ReportPage(rows, null, null);

        ReportEntry last = rows.get(PAGE_SIZE - 1);
        return new ReportPage(rows.subList(0, PAGE_SIZE), last.receivedAt(), last.id());
    }

    @Transactional
    public void review(long reportId, long operatorId, ReviewStatus status) {
        if (reportId <= 0 || status == ReviewStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }

        String update = status == ReviewStatus.RESOLVED ? """
                UPDATE brew_market.trade_reports
                SET review_status = :status, resolved_by = :operatorId, resolved_at = CURRENT_TIMESTAMP
                WHERE id = :id AND review_status = 'NEEDS_ACTION'
                """ : """
                UPDATE brew_market.trade_reports
                SET review_status = :status, reviewed_by = :operatorId, reviewed_at = CURRENT_TIMESTAMP
                WHERE id = :id AND review_status = 'PENDING'
                """;
        int changed = jdbc.sql(update)
                .param("id", reportId)
                .param("operatorId", operatorId)
                .param("status", status.name())
                .update();

        if (changed == 0) {
            boolean exists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM brew_market.trade_reports WHERE id = :id)")
                    .param("id", reportId).query(Boolean.class).single();
            throw new ResponseStatusException(exists ? HttpStatus.CONFLICT : HttpStatus.NOT_FOUND);
        }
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
        } else if (targetType == TargetType.ROOM) {
            inquiries.requireRoomParticipant(targetId, reporterId);
        } else {
            requireReportableMessage(targetId, reporterId);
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

    private void requireReportableMessage(long messageId, long reporterId) {
        boolean allowed = jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1
                    FROM brew_market.inquiry_messages m
                    JOIN brew_market.inquiry_rooms room ON room.id = m.room_id
                    WHERE m.id = :messageId
                      AND m.kind = 'TEXT'
                      AND m.sender_id <> :reporterId
                      AND (room.buyer_id = :reporterId OR room.seller_id = :reporterId)
                )
                """)
                .param("messageId", messageId)
                .param("reporterId", reporterId)
                .query(Boolean.class)
                .single();
        if (!allowed) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}

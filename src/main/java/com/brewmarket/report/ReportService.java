package com.brewmarket.report;

import com.brewmarket.inquiry.InquiryService;
import com.brewmarket.post.PostRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ReportService {
    public enum TargetType { POST, ROOM }
    public enum Reason { FRAUD, ABUSE, PROHIBITED_ITEM, SPAM, OTHER }

    private final PostRepository posts;
    private final InquiryService inquiries;
    private final JdbcClient jdbc;

    ReportService(PostRepository posts, InquiryService inquiries, JdbcClient jdbc) {
        this.posts = posts;
        this.inquiries = inquiries;
        this.jdbc = jdbc;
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

package com.brewmarket.activity;

import com.brewmarket.inquiry.InquiryContactBlocks;
import com.brewmarket.neighborhood.NeighborhoodService;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
class ActivityService {
    enum ApplicationState { NOT_APPLIED, PENDING, ACCEPTED, CLOSED }
    record Activity(String id, String title, String meetingPlace, Instant startsAt, boolean mine,
                    boolean matched, boolean cancelled, ApplicationState applicationState) {}
    record Applicant(String id, String nickname, boolean accepted) {}
    private record ActivityAccess(long organizerId, long neighborhoodId, Instant startsAt, boolean cancelled) {}

    private final NeighborhoodService neighborhoods;
    private final JdbcClient jdbc;
    private final InquiryContactBlocks contactBlocks;

    @Transactional(readOnly = true)
    public List<Activity> list(long memberId, long neighborhoodId) {
        neighborhoods.requireActive(memberId, neighborhoodId);
        return jdbc.sql("""
                SELECT a.id, a.title, a.starts_at, a.organizer_id = :member AS mine,
                       CASE WHEN a.cancelled_at IS NULL AND (a.organizer_id = :member OR own.accepted_at IS NOT NULL)
                            THEN a.meeting_place END AS meeting_place,
                       accepted.applicant_id IS NOT NULL AS matched,
                       a.cancelled_at IS NOT NULL AS cancelled,
                       CASE
                           WHEN a.cancelled_at IS NOT NULL THEN 'CLOSED'
                           WHEN own.accepted_at IS NOT NULL THEN 'ACCEPTED'
                           WHEN accepted.applicant_id IS NOT NULL THEN 'CLOSED'
                           WHEN own.applicant_id IS NOT NULL THEN 'PENDING'
                           ELSE 'NOT_APPLIED'
                       END AS application_state
                FROM brew_market.neighborhood_activities a
                LEFT JOIN brew_market.activity_applications own
                    ON own.activity_id = a.id AND own.applicant_id = :member
                LEFT JOIN brew_market.activity_applications accepted
                    ON accepted.activity_id = a.id AND accepted.accepted_at IS NOT NULL
                WHERE a.neighborhood_id = :neighborhood AND a.starts_at > CURRENT_TIMESTAMP
                    AND (a.cancelled_at IS NULL OR a.organizer_id = :member OR own.applicant_id IS NOT NULL)
                    AND NOT EXISTS (
                        SELECT 1 FROM brew_market.member_contact_blocks b
                        WHERE (b.blocker_id, b.blocked_id)
                            IN ((:member, a.organizer_id), (a.organizer_id, :member))
                    )
                ORDER BY a.starts_at, a.id
                """)
                .param("member", memberId).param("neighborhood", neighborhoodId)
                .query((row, index) -> new Activity(row.getString("id"), row.getString("title"),
                        row.getString("meeting_place"), row.getObject("starts_at", OffsetDateTime.class).toInstant(),
                        row.getBoolean("mine"), row.getBoolean("matched"), row.getBoolean("cancelled"),
                        ApplicationState.valueOf(row.getString("application_state"))))
                .list();
    }

    @Transactional
    public void create(long memberId, long neighborhoodId, String title, String place, Instant startsAt) {
        neighborhoods.requireActive(memberId, neighborhoodId);
        if (!startsAt.isAfter(Instant.now())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        jdbc.sql("""
                INSERT INTO brew_market.neighborhood_activities (organizer_id, neighborhood_id, title, meeting_place, starts_at)
                VALUES (:organizer, :neighborhood, :title, :place, :startsAt)
                """).param("organizer", memberId).param("neighborhood", neighborhoodId)
                .param("title", title.strip()).param("place", place.strip())
                .param("startsAt", startsAt.atOffset(ZoneOffset.UTC)).update();
    }

    @Transactional
    public void cancel(long memberId, long activityId) {
        var activity = lockActivity(activityId);
        if (activity.organizerId() != memberId) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (activity.cancelled()) return;
        if (!activity.startsAt().isAfter(Instant.now())) throw new ResponseStatusException(HttpStatus.CONFLICT);
        jdbc.sql("""
                UPDATE brew_market.neighborhood_activities SET cancelled_at = CURRENT_TIMESTAMP WHERE id = :id
                """).param("id", activityId).update();
    }

    @Transactional
    public void apply(long memberId, long activityId) {
        var activity = lockActivity(activityId);
        neighborhoods.requireActive(memberId, activity.neighborhoodId());
        if (activity.organizerId() == memberId) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        requireNotBlocked(memberId, activity.organizerId());
        requireOpen(activityId, activity);
        jdbc.sql("""
                INSERT INTO brew_market.activity_applications (activity_id, applicant_id)
                VALUES (:activity, :member)
                ON CONFLICT (activity_id, applicant_id) DO NOTHING
                """).param("activity", activityId).param("member", memberId).update();
    }

    @Transactional
    public void withdraw(long memberId, long activityId) {
        var activity = lockActivity(activityId);
        requireOpen(activityId, activity);
        jdbc.sql("""
                DELETE FROM brew_market.activity_applications
                WHERE activity_id = :activity AND applicant_id = :member AND accepted_at IS NULL
                """).param("activity", activityId).param("member", memberId).update();
    }

    @Transactional(readOnly = true)
    public List<Applicant> applicants(long memberId, long activityId) {
        return jdbc.sql("""
                SELECT u.id, u.nickname, request.accepted_at IS NOT NULL AS accepted
                FROM brew_market.neighborhood_activities activity
                JOIN brew_market.activity_applications request ON request.activity_id = activity.id
                JOIN brew_market.users u ON u.id = request.applicant_id
                WHERE activity.id = :activity AND activity.organizer_id = :organizer
                    AND (request.accepted_at IS NOT NULL OR NOT EXISTS (
                        SELECT 1 FROM brew_market.member_contact_blocks b
                        WHERE (b.blocker_id, b.blocked_id)
                            IN ((:organizer, request.applicant_id), (request.applicant_id, :organizer))
                    ))
                ORDER BY request.applicant_id
                """).param("activity", activityId).param("organizer", memberId)
                .query((row, index) -> new Applicant(row.getString("id"), row.getString("nickname"),
                        row.getBoolean("accepted"))).list();
    }

    @Transactional
    public void accept(long memberId, long activityId, long applicantId) {
        var activity = lockActivity(activityId);
        if (activity.organizerId() != memberId) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        neighborhoods.requireActive(memberId, activity.neighborhoodId());
        requireOpen(activityId, activity);
        requireNotBlocked(memberId, applicantId);
        int updated = jdbc.sql("""
                UPDATE brew_market.activity_applications SET accepted_at = CURRENT_TIMESTAMP
                WHERE activity_id = :activity AND applicant_id = :applicant
                """).param("activity", activityId).param("applicant", applicantId).update();
        if (updated == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    private ActivityAccess lockActivity(long id) {
        return jdbc.sql("""
                SELECT organizer_id, neighborhood_id, starts_at, cancelled_at IS NOT NULL AS cancelled
                FROM brew_market.neighborhood_activities WHERE id = :id FOR UPDATE
                """).param("id", id)
                .query((row, index) -> new ActivityAccess(row.getLong("organizer_id"),
                        row.getLong("neighborhood_id"), row.getObject("starts_at", OffsetDateTime.class).toInstant(),
                        row.getBoolean("cancelled")))
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    // 차단 사실이 드러나지 않도록 없는 대상과 같은 응답을 준다.
    private void requireNotBlocked(long memberId, long peerId) {
        if (contactBlocks.lockAndCheckBlocked(memberId, peerId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private void requireOpen(long activityId, ActivityAccess activity) {
        if (activity.cancelled() || !activity.startsAt().isAfter(Instant.now()) || jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM brew_market.activity_applications
                    WHERE activity_id = :activity AND accepted_at IS NOT NULL
                )
                """).param("activity", activityId).query(Boolean.class).single()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
    }
}

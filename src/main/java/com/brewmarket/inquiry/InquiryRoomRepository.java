package com.brewmarket.inquiry;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface InquiryRoomRepository extends JpaRepository<InquiryRoom, Long> {
    interface MeetingRow {
        long getRoomId();
        String getTitle();
        String getCounterpartNickname();
        Instant getMeetingAt();
        String getMeetingPlace();
        long getBuyerId();
        boolean getMeetingConfirmedByBuyer();
    }

    String RESERVED_MEETING_ROWS = """
            select r.id as roomId, p.title as title, peer.nickname as counterpartNickname,
                   p.meetingAt as meetingAt, p.meetingPlace as meetingPlace,
                   r.buyerId as buyerId, p.meetingConfirmedByBuyer as meetingConfirmedByBuyer
            from InquiryRoom r
            join Post p on p.id = r.postId and p.reservationRoomId = r.id
            join User peer on peer.id = case when r.buyerId = :userId then r.sellerId else r.buyerId end
            where (r.buyerId = :userId or r.sellerId = :userId)
              and p.deletedAt is null
              and p.status = com.brewmarket.post.PostStatus.RESERVED
              and p.meetingPlace is not null
            """;

    @Query(RESERVED_MEETING_ROWS + """
              and p.meetingAt > :now
              and (p.meetingAt > :after or (p.meetingAt = :after and r.id > :afterRoomId))
            order by p.meetingAt asc, r.id asc
            """)
    List<MeetingRow> findUpcomingMeetings(@Param("userId") long userId, @Param("now") Instant now,
                                          @Param("after") Instant after, @Param("afterRoomId") long afterRoomId,
                                          Pageable pageable);

    @Query(RESERVED_MEETING_ROWS + """
              and p.meetingAt <= :now
              and (:beforeRoomId = 0 or p.meetingAt < :before
                   or (p.meetingAt = :before and r.id < :beforeRoomId))
            order by p.meetingAt desc, r.id desc
            """)
    List<MeetingRow> findUnresolvedMeetings(@Param("userId") long userId, @Param("now") Instant now,
                                            @Param("before") Instant before, @Param("beforeRoomId") long beforeRoomId,
                                            Pageable pageable);

    String PARTICIPANT_QUERY = """
            select r from InquiryRoom r
            where r.id = :roomId and (r.buyerId = :userId or r.sellerId = :userId)
            """;

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<InquiryRoom> findByPostIdAndBuyerId(long postId, long buyerId);

    @Query("select r.id from InquiryRoom r where r.postId = :postId and r.buyerId = :buyerId")
    Optional<Long> findRoomId(@Param("postId") long postId, @Param("buyerId") long buyerId);

    interface RoomParticipantIds {
        long getRoomId();
        long getBuyerId();
        long getSellerId();
    }

    @Query("""
            select r.id as roomId, r.buyerId as buyerId, r.sellerId as sellerId
            from InquiryRoom r where r.postId = :postId
            """)
    List<RoomParticipantIds> findRoomParticipantIdsByPostId(@Param("postId") long postId);

    @Query("""
            select r from InquiryRoom r
            where (r.buyerId = :first and r.sellerId = :second)
               or (r.buyerId = :second and r.sellerId = :first)
            """)
    List<InquiryRoom> findRoomsBetween(@Param("first") long first, @Param("second") long second);

    @Query(PARTICIPANT_QUERY)
    Optional<InquiryRoom> findParticipantRoom(@Param("roomId") long roomId, @Param("userId") long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(PARTICIPANT_QUERY)
    Optional<InquiryRoom> findParticipantRoomForUpdate(@Param("roomId") long roomId, @Param("userId") long userId);
}

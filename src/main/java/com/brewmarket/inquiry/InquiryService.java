package com.brewmarket.inquiry;

import com.brewmarket.post.Post;
import com.brewmarket.post.PostRepository;
import com.brewmarket.post.PostReservationConflictException;
import com.brewmarket.post.PostStatus;
import com.brewmarket.post.PostStatusConflictException;
import java.time.Instant;
import java.util.List;
import java.util.HashMap;
import java.util.Objects;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class InquiryService {
    private static final int MEETING_PAGE_SIZE = 10;
    private static final int MAX_MEETING_PLACE_LENGTH = 200;
    private static final Instant MAX_MEETING_AT = Instant.parse("9999-12-31T23:59:59Z");

    private final PostRepository postRepository;
    private final InquiryRoomRepository roomRepository;
    private final InquiryMessageRepository messageRepository;
    private final ApplicationEventPublisher events;
    private final InquiryUpdates updates;
    private final InquiryContactBlocks contactBlocks;

    public InquiryService(
            PostRepository postRepository,
            InquiryRoomRepository roomRepository,
            InquiryMessageRepository messageRepository,
            ApplicationEventPublisher events,
            InquiryUpdates updates,
            InquiryContactBlocks contactBlocks
    ) {
        this.postRepository = postRepository;
        this.roomRepository = roomRepository;
        this.messageRepository = messageRepository;
        this.events = events;
        this.updates = updates;
        this.contactBlocks = contactBlocks;
    }

    public record Room(long id, Long postId, String title, String lastMessage,
                       long lastMessageId, boolean unread, long unreadCount, boolean reservationConfirmed) {}
    public record Message(long id, long senderId, String content, InquiryMessage.Kind kind) {}
    public record ContactState(boolean blockedByMe, boolean canSend) {}
    public record BlockedMember(String userId, String nickname) {}
    public record RoomPage(List<Room> rooms, Long nextBefore, long unreadRoomCount) {}
    public record Meeting(long roomId, String title, String counterpartNickname, Instant meetingAt, String meetingPlace,
                          boolean viewerIsBuyer, boolean meetingConfirmedByBuyer) {}
    public record MeetingCursor(Instant meetingAt, long roomId) {}
    public record MeetingPage(List<Meeting> meetings, MeetingCursor next) {}
    public enum MeetingView { UPCOMING, UNRESOLVED }

    @Transactional(readOnly = true)
    public MeetingPage meetings(long userId, MeetingView view, Instant cursorTime, Long cursorRoomId) {
        if ((cursorTime == null) != (cursorRoomId == null) || (cursorRoomId != null && cursorRoomId <= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "약속 조회 기준이 올바르지 않습니다.");
        }

        Instant now = Instant.now();
        Instant cutoff = cursorTime == null ? now : cursorTime;
        long roomId = cursorRoomId == null ? 0 : cursorRoomId;
        var page = PageRequest.of(0, MEETING_PAGE_SIZE + 1);
        var rows = switch (view) {
            case UPCOMING -> roomRepository.findUpcomingMeetings(userId, now, cutoff, roomId, page);
            case UNRESOLVED -> roomRepository.findUnresolvedMeetings(userId, now, cutoff, roomId, page);
        };

        var meetings = rows.stream().limit(MEETING_PAGE_SIZE)
                .map(row -> new Meeting(row.getRoomId(), row.getTitle(), row.getCounterpartNickname(),
                        row.getMeetingAt(), row.getMeetingPlace(), row.getBuyerId() == userId,
                        row.getMeetingConfirmedByBuyer()))
                .toList();

        MeetingCursor next = null;

        if (rows.size() > MEETING_PAGE_SIZE) {
            Meeting last = meetings.getLast();
            next = new MeetingCursor(last.meetingAt(), last.roomId());
        }

        return new MeetingPage(meetings, next);
    }

    public enum ReservationState { AVAILABLE, RESERVED_HERE, RESERVED_ELSEWHERE, LEGACY_RESERVED, COMPLETED_HERE, COMPLETED, UNAVAILABLE }
    public enum ReservationAction {
        CONFIRM("판매자가 예약을 확정했습니다."),
        RESCHEDULE("판매자가 약속 시간 또는 장소를 변경했습니다."),
        CANCEL("판매자가 예약을 취소했습니다."),
        COMPLETE("판매자가 거래를 완료했습니다.");

        private final String historyMessage;

        ReservationAction(String historyMessage) {
            this.historyMessage = historyMessage;
        }
    }
    public record Reservation(ReservationState state, Long version, Instant meetingAt, String meetingPlace,
                              Long meetingVersion, boolean meetingConfirmedByBuyer, Long buyerCancellationVersion,
                              boolean canReportTradeOutcome, InquiryRoom.TradeOutcome buyerTradeOutcome) {}

    @Transactional(readOnly = true)
    public Reservation reservation(long roomId, long userId) {
        InquiryRoom room = requireParticipant(roomId, userId, false);
        Post post = room.postId == null ? null : postRepository.findByIdAndDeletedAtIsNull(room.postId).orElse(null);
        return toReservation(post, room, userId);
    }

    @Transactional
    public void changeReservation(long roomId, long userId, ReservationAction action, long version,
                                  Instant meetingAt, String meetingPlace) {
        InquiryRoom room = requireParticipant(roomId, userId, false);

        boolean buyerCancellation = action == ReservationAction.CANCEL && room.buyerId == userId;
        if (room.sellerId != userId && !buyerCancellation) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "판매자만 예약을 변경할 수 있습니다.");
        }
        if (room.postId == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }

        // 서로 다른 대화에서 들어온 요청도 동일한 게시글 행에서 순서를 결정한다.
        Post post = findActivePostForUpdate(room.postId);

        if (post.getSellerId() != room.sellerId) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        requireReservationVersion(post, version);

        switch (action) {
            case CONFIRM -> post.reserveFor(roomId, meetingAt, validateMeetingDetails(meetingAt, meetingPlace));
            case RESCHEDULE -> {
                String place = validateMeetingDetails(meetingAt, meetingPlace);
                if (!post.rescheduleReservation(roomId, meetingAt, place)) {
                    return;
                }
            }
            case CANCEL -> post.cancelReservation(roomId);
            case COMPLETE -> post.completeReservation(roomId);
        }

        // 일반 메시지와 같은 방 잠금으로 메시지 번호와 읽음 위치의 순서를 유지한다.
        InquiryRoom lockedRoom = requireParticipant(roomId, userId, true);

        if (action == ReservationAction.COMPLETE) {
            lockedRoom.tradeCompletedHere = true;
        }

        String historyMessage = buyerCancellation ? "구매자가 예약을 취소했습니다." : action.historyMessage;
        messageRepository.save(
                new InquiryMessage(lockedRoom, userId, historyMessage, InquiryMessage.Kind.SYSTEM)
        );

        if (action == ReservationAction.RESCHEDULE) {
            publishRoomChanged(lockedRoom);
        } else {
            updates.publishReservationChange(room.postId);
        }
    }

    @Transactional
    public void confirmMeeting(long roomId, long userId, long meetingVersion) {
        InquiryRoom room = requireParticipant(roomId, userId, false);
        if (room.buyerId != userId) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "구매자만 약속을 확인할 수 있습니다.");
        }
        if (room.postId == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }

        Post post = findActivePostForUpdate(room.postId);
        requireReservationVersion(post, meetingVersion);

        if (post.confirmMeetingByBuyer(roomId)) {
            publishRoomChanged(room);
        }
    }

    @Transactional
    public void recordTradeOutcome(long roomId, long userId, InquiryRoom.TradeOutcome outcome) {
        InquiryRoom room = requireParticipant(roomId, userId, true);

        if (room.buyerId != userId) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "구매자만 거래 결과를 남길 수 있습니다.");
        }

        if (room.buyerTradeOutcome == outcome) {
            return;
        }

        if (room.buyerTradeOutcome != null) {
            throw new PostReservationConflictException("이미 거래 결과를 남겼습니다.");
        }

        if (!room.tradeCompletedHere) {
            throw new PostReservationConflictException("이 대화에서 완료된 거래의 결과만 남길 수 있습니다.");
        }

        room.buyerTradeOutcome = outcome;
    }

    private Post findActivePostForUpdate(long postId) {
        return postRepository.findByIdForUpdate(postId)
                .filter(post -> post.getDeletedAt() == null)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private void requireReservationVersion(Post post, long version) {
        if (!Objects.equals(post.getVersion(), version)) {
            throw new PostReservationConflictException("게시글 상태가 변경되었습니다. 확인한 뒤 다시 시도해 주세요.");
        }
    }

    private String validateMeetingDetails(Instant meetingAt, String meetingPlace) {
        if (meetingAt == null || !meetingAt.isAfter(Instant.now()) || meetingAt.isAfter(MAX_MEETING_AT)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "현재보다 늦은 약속 시간을 입력해 주세요.");
        }
        String place = meetingPlace == null ? "" : meetingPlace.strip();
        if (place.isEmpty() || place.length() > MAX_MEETING_PLACE_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "만날 장소를 200자 이내로 입력해 주세요.");
        }
        return place;
    }

    private Reservation toReservation(Post post, InquiryRoom room, long userId) {
        boolean buyer = room.buyerId == userId;
        InquiryRoom.TradeOutcome tradeOutcome = buyer ? room.buyerTradeOutcome : null;
        boolean canReportTradeOutcome = buyer && room.tradeCompletedHere && tradeOutcome == null;

        if (post == null) {
            return new Reservation(ReservationState.UNAVAILABLE, null, null, null, null, false, null,
                    canReportTradeOutcome, tradeOutcome);
        }

        ReservationState state;
        if (post.getStatus() == PostStatus.FOR_SALE) {
            state = ReservationState.AVAILABLE;
        } else if (post.getStatus() == PostStatus.COMPLETED) {
            state = post.isReservedFor(room.id) ? ReservationState.COMPLETED_HERE : ReservationState.COMPLETED;
        } else if (post.isReservedFor(room.id)) {
            state = ReservationState.RESERVED_HERE;
        } else {
            state = post.hasSelectedReservation() ? ReservationState.RESERVED_ELSEWHERE : ReservationState.LEGACY_RESERVED;
        }
        boolean showMeeting = state == ReservationState.RESERVED_HERE;
        Instant meetingAt = showMeeting ? post.getMeetingAt() : null;
        String meetingPlace = showMeeting ? post.getMeetingPlace() : null;
        Long meetingVersion = buyer && meetingAt != null && meetingPlace != null
                ? post.getVersion() : null;
        Long buyerCancellationVersion = showMeeting && buyer ? post.getVersion() : null;

        return new Reservation(state, post.getSellerId() == userId ? post.getVersion() : null,
                meetingAt, meetingPlace, meetingVersion, showMeeting && post.isMeetingConfirmedByBuyer(),
                buyerCancellationVersion, canReportTradeOutcome, tradeOutcome);
    }

    @Transactional
    public long inquire(long postId, long buyerId, String content) {
        validate(content);

        // 같은 게시글의 첫 문의는 방 조회와 생성이 겹치지 않도록 순서대로 처리한다.
        Post post = postRepository.findByIdForUpdate(postId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (post.getDeletedAt() != null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        if (post.getSellerId() == buyerId) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "내 게시글에는 문의할 수 없습니다.");
        }

        contactBlocks.requireCanSend(buyerId, post.getSellerId());
        InquiryRoom room = roomRepository.findByPostIdAndBuyerId(postId, buyerId)
                .orElseGet(() -> {
                    if (post.getStatus() == PostStatus.COMPLETED) {
                        throw new PostStatusConflictException("거래가 완료된 게시글에는 새 문의를 보낼 수 없습니다.");
                    }

                    return roomRepository.save(new InquiryRoom(post, buyerId));
                });
        messageRepository.save(new InquiryMessage(room, buyerId, content));
        publishRoomChanged(room);
        return room.id;
    }

    @Transactional
    public void send(long roomId, long userId, String content) {
        validate(content);

        InquiryRoom participantRoom = requireParticipant(roomId, userId, false);
        contactBlocks.requireCanSend(userId, peerId(participantRoom, userId));
        // 방 잠금을 획득한 뒤 메시지 번호를 생성해 읽음 위치와 저장 순서를 맞춘다.
        InquiryRoom room = requireParticipant(roomId, userId, true);
        messageRepository.save(new InquiryMessage(room, userId, content));
        publishRoomChanged(room);
    }

    @Transactional(readOnly = true)
    public ContactState contactState(long roomId, long userId) {
        InquiryRoom room = requireParticipant(roomId, userId, false);
        return contactBlocks.state(userId, peerId(room, userId));
    }

    @Transactional
    public void changeContactBlock(long roomId, long userId, boolean blocked) {
        InquiryRoom room = requireParticipant(roomId, userId, false);
        updateContactBlock(userId, peerId(room, userId), blocked);
    }

    @Transactional(readOnly = true)
    public List<BlockedMember> blockedMembers(long userId) {
        return contactBlocks.listBlockedMembers(userId);
    }

    @Transactional
    public void unblockMember(long userId, long peerId) {
        if (peerId <= 0 || peerId == userId) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        updateContactBlock(userId, peerId, false);
    }

    private void updateContactBlock(long userId, long peerId, boolean blocked) {
        if (contactBlocks.change(userId, peerId, blocked)) {
            for (InquiryRoom affected : roomRepository.findRoomsBetween(userId, peerId)) {
                publishRoomChanged(affected);
            }
        }
    }

    private long peerId(InquiryRoom room, long userId) {
        return room.buyerId == userId ? room.sellerId : room.buyerId;
    }

    @Transactional(readOnly = true)
    public Long findRoom(long postId, long buyerId) {
        return roomRepository.findRoomId(postId, buyerId).orElse(null);
    }

    @Transactional(readOnly = true)
    public RoomPage rooms(long userId, long before) {
        return rooms(userId, before, false);
    }

    @Transactional(readOnly = true)
    public RoomPage rooms(long userId, long before, boolean unreadOnly) {
        long unreadRoomCount = messageRepository.countUnreadRooms(userId);
        var rows = messageRepository.findLatestMessages(userId, before, unreadOnly, PageRequest.of(0, 11));
        if (rows.isEmpty()) {
            return new RoomPage(List.of(), null, unreadRoomCount);
        }

        var page = rows.subList(0, Math.min(10, rows.size()));
        List<Long> roomIds = page.stream().map(InquiryMessageRepository.LatestMessage::getRoomId).toList();
        var unreadCounts = new HashMap<Long, Long>();
        messageRepository.findUnreadCounts(roomIds, userId)
                .forEach(row -> unreadCounts.put(row.getRoomId(), row.getCount()));

        List<Room> rooms = page.stream().map(row -> {
            long count = unreadCounts.getOrDefault(row.getRoomId(), 0L);
            return new Room(row.getRoomId(), row.getPostId(), row.getTitle(), row.getContent(),
                    row.getMessageId(), count > 0, count, row.getReservationConfirmed());
        }).toList();
        return new RoomPage(rooms, rows.size() > 10 ? rooms.getLast().lastMessageId() : null, unreadRoomCount);
    }

    @Transactional(readOnly = true)
    public List<Message> messages(long roomId, long userId) {
        requireParticipant(roomId, userId, false);
        return messageRepository.findByRoom_IdOrderById(roomId);
    }

    @Transactional(readOnly = true)
    public void checkParticipant(long roomId, long userId) {
        requireParticipant(roomId, userId, false);
    }

    @Transactional(readOnly = true)
    public long peerLastReadId(long roomId, long userId) {
        InquiryRoom room = requireParticipant(roomId, userId, false);
        return room.buyerId == userId ? room.sellerLastReadId : room.buyerLastReadId;
    }

    @Transactional
    public void markRead(long roomId, long userId, long messageId) {
        InquiryRoom room = requireParticipant(roomId, userId, true);
        if (!messageRepository.existsByIdAndRoom_Id(messageId, roomId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "해당 대화방의 메시지 번호가 필요합니다.");
        }
        long previousReadId = room.buyerId == userId ? room.buyerLastReadId : room.sellerLastReadId;
        if (messageId > previousReadId) {
            room.markRead(userId, messageId);
            publishRoomChanged(room);
        }
    }

    private void publishRoomChanged(InquiryRoom room) {
        events.publishEvent(new InquiryUpdates.RoomChanged(room.id, room.buyerId, room.sellerId));
    }

    @Transactional(readOnly = true)
    public void requireRoomParticipant(long roomId, long userId) {
        requireParticipant(roomId, userId, false);
    }

    private InquiryRoom requireParticipant(long roomId, long userId, boolean forUpdate) {
        var room = forUpdate
                ? roomRepository.findParticipantRoomForUpdate(roomId, userId)
                : roomRepository.findParticipantRoom(roomId, userId);
        return room.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private void validate(String content) {
        if (content == null || content.length() > 2000
                || content.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "메시지는 공백 외 문자를 포함해 2000자 이하로 입력해 주세요.");
        }
    }
}

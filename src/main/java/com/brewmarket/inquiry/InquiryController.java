package com.brewmarket.inquiry;

import com.brewmarket.auth.BrewOidcUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/inquiries")
public class InquiryController {
    private final InquiryService service;
    private final InquiryUpdates updates;

    InquiryController(InquiryService service, InquiryUpdates updates) {
        this.service = service;
        this.updates = updates;
    }

    public record InquiryRequest(Long postId, String content) {}
    public record InquiryResponse(long roomId) {}
    public record MessageRequest(String content) {}
    public record ReadRequest(Long messageId) {}
    public record ReadState(long peerLastReadId) {}
    public record ReservationRequest(@NotNull InquiryService.ReservationAction action,
                                     @NotNull @PositiveOrZero Long version,
                                     Instant meetingAt, String meetingPlace) {}
    public record MeetingConfirmationRequest(@NotNull @PositiveOrZero Long meetingVersion) {}
    public record TradeOutcomeRequest(@NotNull InquiryRoom.TradeOutcome outcome) {}

    @GetMapping("/{id}/reservation")
    public InquiryService.Reservation reservation(@AuthenticationPrincipal BrewOidcUser user,
                                                   @PathVariable("id") long id) {
        return service.reservation(id, userId(user));
    }

    @PatchMapping("/{id}/reservation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeReservation(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("id") long id,
                                  @Valid @RequestBody ReservationRequest request) {
        service.changeReservation(id, userId(user), request.action(), request.version(),
                request.meetingAt(), request.meetingPlace());
    }

    @PutMapping("/{id}/reservation/confirmation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirmMeeting(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("id") long id,
                               @Valid @RequestBody MeetingConfirmationRequest request) {
        service.confirmMeeting(id, userId(user), request.meetingVersion());
    }

    @PutMapping("/{id}/reservation/trade-outcome")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void recordTradeOutcome(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("id") long id,
                                   @Valid @RequestBody TradeOutcomeRequest request) {
        service.recordTradeOutcome(id, userId(user), request.outcome());
    }

    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> events(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("id") long id) {
        service.checkParticipant(id, userId(user));
        return eventStream(updates.subscribe(id));
    }

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> listEvents(@AuthenticationPrincipal BrewOidcUser user) {
        return eventStream(updates.subscribeList(userId(user)));
    }

    private ResponseEntity<SseEmitter> eventStream(SseEmitter emitter) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-cache, no-transform")
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    @GetMapping("/{id}/read")
    public ReadState readState(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("id") long id) {
        return new ReadState(service.peerLastReadId(id, userId(user)));
    }

    @PutMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markRead(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("id") long id,
                         @RequestBody ReadRequest request) {
        if (request.messageId() == null || request.messageId() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        service.markRead(id, userId(user), request.messageId());
    }

    @PostMapping
    public InquiryResponse inquire(@AuthenticationPrincipal BrewOidcUser user, @RequestBody InquiryRequest request) {
        if (request.postId() == null || request.postId() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return new InquiryResponse(service.inquire(request.postId(), userId(user), request.content()));
    }

    @GetMapping("/by-post/{postId}")
    public ExistingRoomResponse existingRoom(@AuthenticationPrincipal BrewOidcUser user,
                                             @PathVariable("postId") long postId) {
        return new ExistingRoomResponse(service.findRoom(postId, userId(user)));
    }

    public record ExistingRoomResponse(Long roomId) {}

    @GetMapping("/upcoming-meetings")
    public InquiryService.MeetingPage upcomingMeetings(@AuthenticationPrincipal BrewOidcUser user,
            @RequestParam(name = "after", required = false) Instant after,
            @RequestParam(name = "afterRoomId", required = false) Long afterRoomId) {
        return service.meetings(userId(user), InquiryService.MeetingView.UPCOMING, after, afterRoomId);
    }

    @GetMapping("/unresolved-meetings")
    public InquiryService.MeetingPage unresolvedMeetings(@AuthenticationPrincipal BrewOidcUser user,
            @RequestParam(name = "before", required = false) Instant before,
            @RequestParam(name = "beforeRoomId", required = false) Long beforeRoomId) {
        return service.meetings(userId(user), InquiryService.MeetingView.UNRESOLVED, before, beforeRoomId);
    }

    @GetMapping
    public InquiryService.RoomPage rooms(@AuthenticationPrincipal BrewOidcUser user,
                                         @RequestParam(value = "before", required = false) Long before,
                                         @RequestParam(value = "unreadOnly", defaultValue = "false") boolean unreadOnly) {
        return service.rooms(userId(user), before == null ? Long.MAX_VALUE : before, unreadOnly);
    }

    @GetMapping("/{id}/messages")
    public List<InquiryService.Message> messages(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("id") long id) {
        return service.messages(id, userId(user));
    }

    @PostMapping("/{id}/messages")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void send(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("id") long id,
                     @RequestBody MessageRequest request) {
        service.send(id, userId(user), request.content());
    }

    @GetMapping("/{id}/contact-block")
    public InquiryService.ContactState contactState(@AuthenticationPrincipal BrewOidcUser user,
                                                     @PathVariable("id") long id) {
        return service.contactState(id, userId(user));
    }

    @PutMapping("/{id}/contact-block")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void blockContact(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("id") long id) {
        service.changeContactBlock(id, userId(user), true);
    }

    @DeleteMapping("/{id}/contact-block")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unblockContact(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("id") long id) {
        service.changeContactBlock(id, userId(user), false);
    }

    @GetMapping("/contact-blocks")
    public List<InquiryService.BlockedMember> blockedMembers(@AuthenticationPrincipal BrewOidcUser user) {
        return service.blockedMembers(userId(user));
    }

    @DeleteMapping("/contact-blocks/{peerId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unblockMember(@AuthenticationPrincipal BrewOidcUser user, @PathVariable("peerId") long peerId) {
        service.unblockMember(userId(user), peerId);
    }

    @ExceptionHandler(InquiryContactBlocks.ContactBlockedException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public Map<String, String> contactBlocked(InquiryContactBlocks.ContactBlockedException exception) {
        return Map.of("code", "INQUIRY_CONTACT_BLOCKED", "message", exception.getMessage());
    }

    private long userId(BrewOidcUser user) {
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return user.getUserId();
    }
}

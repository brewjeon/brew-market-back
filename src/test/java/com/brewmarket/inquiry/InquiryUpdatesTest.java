package com.brewmarket.inquiry;

import com.brewmarket.auth.AuthenticatedUser;
import com.brewmarket.auth.BrewOidcUser;
import com.brewmarket.post.PostService;
import com.brewmarket.post.PostStatus;
import com.brewmarket.user.User;
import com.brewmarket.user.UserRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest(properties = "BREW_MARKET_REPORT_OPERATOR_IDS=900000001")
@AutoConfigureMockMvc
class InquiryUpdatesTest {
    @Container
    @ServiceConnection
    static PostgreSQLContainer database = new PostgreSQLContainer(
            DockerImageName.parse("postgis/postgis:17-3.5").asCompatibleSubstituteFor("postgres")
    );

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository users;
    @Autowired private PostService posts;
    @Autowired private InquiryService inquiries;
    @Autowired private JdbcClient jdbc;

    @Test
    void matchesOneVerifiedNeighborAndRevealsThePlaceOnlyAfterAcceptance() throws Exception {
        long organizer = createUser();
        long applicant = createUser();
        long otherApplicant = createUser();
        long outsider = createUser();
        long neighborhood = jdbc.sql("""
                INSERT INTO brew_market.neighborhoods (code, name) VALUES (:code, '산책 동네') RETURNING id
                """).param("code", UUID.randomUUID().toString().replace("-", "")).query(Long.class).single();
        for (long user : new long[] {organizer, applicant, otherApplicant}) {
            jdbc.sql("""
                    INSERT INTO brew_market.user_neighborhood_verifications (user_id, neighborhood_id, expires_at)
                    VALUES (:user, :neighborhood, now() + interval '1 day')
                    """).param("user", user).param("neighborhood", neighborhood).update();
        }

        String body = """
                {"neighborhoodId":%d,"title":"동네 산책","meetingPlace":"공원 입구","startsAt":"%s"}
                """.formatted(neighborhood, Instant.now().plus(1, ChronoUnit.DAYS));
        mockMvc.perform(post("/activities").with(oidcLogin().oidcUser(member(organizer))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNoContent());
        long activityId = jdbc.sql("select id from brew_market.neighborhood_activities where organizer_id = :organizer")
                .param("organizer", organizer).query(Long.class).single();
        mockMvc.perform(get("/activities").param("neighborhoodId", Long.toString(neighborhood))
                        .with(oidcLogin().oidcUser(member(applicant))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].meetingPlace").doesNotExist());
        mockMvc.perform(put("/activities/{id}/application", activityId)
                        .with(oidcLogin().oidcUser(member(outsider))).with(csrf()))
                .andExpect(status().isForbidden());
        for (long user : new long[] {applicant, applicant, otherApplicant}) {
            mockMvc.perform(put("/activities/{id}/application", activityId)
                            .with(oidcLogin().oidcUser(member(user))).with(csrf()))
                    .andExpect(status().isNoContent());
        }
        mockMvc.perform(delete("/activities/{id}/application", activityId)
                        .with(oidcLogin().oidcUser(member(otherApplicant))).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(put("/activities/{id}/applicants/{member}/accept", activityId, otherApplicant)
                        .with(oidcLogin().oidcUser(member(organizer))).with(csrf()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/activities/{id}/applicants", activityId)
                        .with(oidcLogin().oidcUser(member(organizer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        mockMvc.perform(put("/activities/{id}/applicants/{member}/accept", activityId, applicant)
                        .with(oidcLogin().oidcUser(member(otherApplicant))).with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/activities/{id}/applicants/{member}/accept", activityId, applicant)
                        .with(oidcLogin().oidcUser(member(organizer))).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/activities/{id}/application", activityId)
                        .with(oidcLogin().oidcUser(member(applicant))).with(csrf()))
                .andExpect(status().isConflict());
        mockMvc.perform(put("/activities/{id}/applicants/{member}/accept", activityId, otherApplicant)
                        .with(oidcLogin().oidcUser(member(organizer))).with(csrf()))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/activities").param("neighborhoodId", Long.toString(neighborhood))
                        .with(oidcLogin().oidcUser(member(applicant))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].applicationState").value("ACCEPTED"))
                .andExpect(jsonPath("$[0].meetingPlace").value("공원 입구"));

        mockMvc.perform(put("/activities/{id}/cancellation", activityId)
                        .with(oidcLogin().oidcUser(member(applicant))).with(csrf()))
                .andExpect(status().isForbidden());
        for (int attempt = 0; attempt < 2; attempt++) {
            mockMvc.perform(put("/activities/{id}/cancellation", activityId)
                            .with(oidcLogin().oidcUser(member(organizer))).with(csrf()))
                    .andExpect(status().isNoContent());
        }
        mockMvc.perform(put("/activities/{id}/application", activityId)
                        .with(oidcLogin().oidcUser(member(otherApplicant))).with(csrf()))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/activities").param("neighborhoodId", Long.toString(neighborhood))
                        .with(oidcLogin().oidcUser(member(applicant))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].cancelled").value(true))
                .andExpect(jsonPath("$[0].meetingPlace").doesNotExist());
        mockMvc.perform(get("/activities").param("neighborhoodId", Long.toString(neighborhood))
                        .with(oidcLogin().oidcUser(member(otherApplicant))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void hidesActivitiesAndRejectsMatchingBetweenBlockedMembersInEitherDirection() throws Exception {
        long organizer = createUser();
        long applicant = createUser();
        long neighborhood = jdbc.sql("""
                INSERT INTO brew_market.neighborhoods (code, name) VALUES (:code, '산책 동네') RETURNING id
                """).param("code", UUID.randomUUID().toString().replace("-", "")).query(Long.class).single();
        for (long user : new long[] {organizer, applicant}) {
            jdbc.sql("""
                    INSERT INTO brew_market.user_neighborhood_verifications (user_id, neighborhood_id, expires_at)
                    VALUES (:user, :neighborhood, now() + interval '1 day')
                    """).param("user", user).param("neighborhood", neighborhood).update();
        }
        long activityId = jdbc.sql("""
                INSERT INTO brew_market.neighborhood_activities
                    (organizer_id, neighborhood_id, title, meeting_place, starts_at)
                VALUES (:organizer, :neighborhood, '동네 산책', '공원 입구', now() + interval '1 day') RETURNING id
                """).param("organizer", organizer).param("neighborhood", neighborhood).query(Long.class).single();

        for (long[] block : new long[][] {{organizer, applicant}, {applicant, organizer}}) {
            block(block[0], block[1]);
            mockMvc.perform(get("/activities").param("neighborhoodId", Long.toString(neighborhood))
                            .with(oidcLogin().oidcUser(member(applicant))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(0));
            mockMvc.perform(put("/activities/{id}/application", activityId)
                            .with(oidcLogin().oidcUser(member(applicant))).with(csrf()))
                    .andExpect(status().isNotFound());
            jdbc.sql("DELETE FROM brew_market.member_contact_blocks WHERE blocker_id = :blocker")
                    .param("blocker", block[0]).update();
        }

        // 신청한 뒤에 차단해도 신청자 목록과 수락에서 제외한다.
        mockMvc.perform(put("/activities/{id}/application", activityId)
                        .with(oidcLogin().oidcUser(member(applicant))).with(csrf()))
                .andExpect(status().isNoContent());
        block(applicant, organizer);
        mockMvc.perform(get("/activities/{id}/applicants", activityId)
                        .with(oidcLogin().oidcUser(member(organizer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(put("/activities/{id}/applicants/{member}/accept", activityId, applicant)
                        .with(oidcLogin().oidcUser(member(organizer))).with(csrf()))
                .andExpect(status().isNotFound());

        jdbc.sql("DELETE FROM brew_market.member_contact_blocks WHERE blocker_id = :blocker")
                .param("blocker", applicant).update();
        mockMvc.perform(put("/activities/{id}/applicants/{member}/accept", activityId, applicant)
                        .with(oidcLogin().oidcUser(member(organizer))).with(csrf()))
                .andExpect(status().isNoContent());
    }

    private void block(long blocker, long blocked) {
        jdbc.sql("INSERT INTO brew_market.member_contact_blocks (blocker_id, blocked_id) VALUES (:blocker, :blocked)")
                .param("blocker", blocker).param("blocked", blocked).update();
    }

    @Test
    void acceptsReportsOnceAndRejectsRoomReportsFromNonParticipants() throws Exception {
        long seller = createUser();
        long buyer = createUser();
        long outsider = createUser();
        long postId = posts.create(seller, "신고 테스트 물품", "설명", 1000L);
        long roomId = inquiries.inquire(postId, buyer, "구매 문의");
        String reason = "{\"reason\":\"FRAUD\"}";

        mockMvc.perform(post("/reports/POST/{id}", postId).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(reason))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/reports/POST/{id}", postId).with(oidcLogin().oidcUser(member(seller))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(reason))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/reports/ROOM/{id}", roomId).with(oidcLogin().oidcUser(member(outsider))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(reason))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/reports/POST/{id}", postId).with(oidcLogin().oidcUser(member(buyer))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());

        for (int attempt = 0; attempt < 2; attempt++) {
            mockMvc.perform(post("/reports/POST/{id}", postId).with(oidcLogin().oidcUser(member(buyer))).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(reason))
                    .andExpect(status().isNoContent());
            mockMvc.perform(post("/reports/ROOM/{id}", roomId).with(oidcLogin().oidcUser(member(buyer))).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(reason))
                    .andExpect(status().isNoContent());
        }

        var reportedTypes = jdbc.sql("select target_type from brew_market.trade_reports where reporter_id = :buyer order by target_type")
                .param("buyer", buyer).query(String.class).list();
        assertEquals(List.of("POST", "ROOM"), reportedTypes);
        assertEquals(0L, jdbc.sql("select count(*) from brew_market.trade_reports where reporter_id = :outsider")
                .param("outsider", outsider).query(Long.class).single());
    }

    @Test
    void reportsOnlyReceivedMessagesAndShowsTheirContentToOperators() throws Exception {
        long seller = createUser();
        long buyer = createUser();
        long outsider = createUser();
        long postId = posts.create(seller, "머그컵", "설명", 1000L);
        long roomId = inquiries.inquire(postId, buyer, "구매 문의");
        inquiries.send(roomId, seller, "신고 대상 메시지");
        long messageId = inquiries.messages(roomId, buyer).getLast().id();
        String reason = "{\"reason\":\"ABUSE\"}";

        for (long deniedUser : new long[] {seller, outsider}) {
            mockMvc.perform(post("/reports/MESSAGE/{id}", messageId)
                            .with(oidcLogin().oidcUser(member(deniedUser))).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(reason))
                    .andExpect(status().isNotFound());
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            mockMvc.perform(post("/reports/MESSAGE/{id}", messageId)
                            .with(oidcLogin().oidcUser(member(buyer))).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(reason))
                    .andExpect(status().isNoContent());
        }
        mockMvc.perform(get("/reports/mine").with(oidcLogin().oidcUser(member(buyer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].reportedMessage").doesNotExist());
        mockMvc.perform(get("/reports/operator").with(oidcLogin().oidcUser(member(900000001L))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.targetType == 'MESSAGE' && @.targetId == '%s')].reportedMessage",
                        messageId).value(org.hamcrest.Matchers.contains("신고 대상 메시지")));
    }

    @Test
    void listsOnlyTheSignedInReportersHistoryAcrossPages() throws Exception {
        long reporter = createUser();
        long otherReporter = createUser();
        jdbc.sql("""
                INSERT INTO brew_market.trade_reports (reporter_id, target_type, target_id, reason)
                SELECT :reporter, 'POST', n, 'SPAM' FROM generate_series(1, 21) AS n ORDER BY n
                """).param("reporter", reporter).update();
        jdbc.sql("""
                INSERT INTO brew_market.trade_reports (reporter_id, target_type, target_id, reason)
                VALUES (:reporter, 'ROOM', 1, 'ABUSE')
                """).param("reporter", otherReporter).update();

        mockMvc.perform(get("/reports/mine")).andExpect(status().isUnauthorized());
        var first = mockMvc.perform(get("/reports/mine").param("reporterId", Long.toString(otherReporter))
                        .with(oidcLogin().oidcUser(member(reporter))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(20))
                .andExpect(jsonPath("$.items[0].targetId").value("21"))
                .andExpect(jsonPath("$.items[19].targetId").value("2"))
                .andReturn();
        var body = com.jayway.jsonpath.JsonPath.parse(first.getResponse().getContentAsString());
        String beforeTime = body.read("$.nextBeforeTime");
        String beforeId = body.read("$.nextBeforeId");

        mockMvc.perform(get("/reports/mine").param("beforeTime", beforeTime).param("beforeId", beforeId)
                        .with(oidcLogin().oidcUser(member(reporter))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].targetId").value("1"));
        mockMvc.perform(get("/reports/mine").param("beforeId", beforeId)
                        .with(oidcLogin().oidcUser(member(reporter))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void onlyAnOperatorCanRecordTheFirstReviewResult() throws Exception {
        long reporter = createUser();
        long operator = 900000001L;
        jdbc.sql("insert into brew_market.users (id, email, nickname) values (:id, 'report-operator@example.com', '운영자')")
                .param("id", operator).update();
        long reportId = jdbc.sql("""
                INSERT INTO brew_market.trade_reports (reporter_id, target_type, target_id, reason)
                VALUES (:reporter, 'ROOM', 765, 'ABUSE') RETURNING id
                """).param("reporter", reporter).query(Long.class).single();
        String needsAction = "{\"status\":\"NEEDS_ACTION\"}";
        String resolved = "{\"status\":\"RESOLVED\"}";

        mockMvc.perform(get("/reports/operator").with(oidcLogin().oidcUser(member(reporter))))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/reports/operator/{id}", reportId).with(oidcLogin().oidcUser(member(reporter))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(needsAction))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/reports/operator").with(oidcLogin().oidcUser(member(operator))))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/reports/operator/{id}", reportId).with(oidcLogin().oidcUser(member(operator))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(resolved))
                .andExpect(status().isConflict());
        mockMvc.perform(patch("/reports/operator/{id}", reportId).with(oidcLogin().oidcUser(member(operator))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(needsAction))
                .andExpect(status().isNoContent());
        mockMvc.perform(patch("/reports/operator/{id}", reportId).with(oidcLogin().oidcUser(member(operator))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"CLOSED\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/reports/mine").with(oidcLogin().oidcUser(member(reporter))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].reviewStatus").value("NEEDS_ACTION"));
        assertEquals(operator, jdbc.sql("select reviewed_by from brew_market.trade_reports where id = :id")
                .param("id", reportId).query(Long.class).single());
        String reviewedAt = jdbc.sql("select cast(reviewed_at as text) from brew_market.trade_reports where id = :id")
                .param("id", reportId).query(String.class).single();

        mockMvc.perform(patch("/reports/operator/{id}", reportId).with(oidcLogin().oidcUser(member(reporter))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(resolved))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/reports/operator/{id}", reportId).with(oidcLogin().oidcUser(member(operator))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(resolved))
                .andExpect(status().isNoContent());
        mockMvc.perform(patch("/reports/operator/{id}", reportId).with(oidcLogin().oidcUser(member(operator))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(resolved))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/reports/operator").param("status", "RESOLVED")
                        .with(oidcLogin().oidcUser(member(operator))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(reportId)));
        mockMvc.perform(get("/reports/mine").with(oidcLogin().oidcUser(member(reporter))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].reviewStatus").value("RESOLVED"));
        assertEquals(reviewedAt, jdbc.sql("select cast(reviewed_at as text) from brew_market.trade_reports where id = :id")
                .param("id", reportId).query(String.class).single());
        assertEquals(operator, jdbc.sql("select resolved_by from brew_market.trade_reports where id = :id")
                .param("id", reportId).query(Long.class).single());
    }

    @Test
    void sendsUpdatesForNewMessagesAndReadProgressOnlyToRoomParticipants() throws Exception {
        long sellerId = createUser();
        long buyerId = createUser();
        long strangerId = createUser();
        long postId = posts.create(sellerId, "머그컵", "판매합니다", 1000L);
        long roomId = inquiries.inquire(postId, buyerId, "판매 중인가요?");
        long firstId = inquiries.messages(roomId, buyerId).getFirst().id();

        mockMvc.perform(get("/inquiries/{id}/events", roomId).with(oidcLogin().oidcUser(member(strangerId))))
                .andExpect(status().isNotFound());
        var subscription = mockMvc.perform(
                        get("/inquiries/{id}/events", roomId).with(oidcLogin().oidcUser(member(buyerId))))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();

        try {
            inquiries.send(roomId, sellerId, "네, 판매 중입니다.");
            long replyId = inquiries.messages(roomId, buyerId).getLast().id();
            assertEquals(1, changeCount(subscription.getResponse().getContentAsString()));

            inquiries.markRead(roomId, buyerId, replyId);
            inquiries.markRead(roomId, buyerId, firstId);
            assertEquals(2, changeCount(subscription.getResponse().getContentAsString()));
        } finally {
            subscription.getRequest().getAsyncContext().complete();
        }
    }

    private long createUser() {
        return users.save(new User(UUID.randomUUID() + "@example.com", "테스트 회원")).getId();
    }

    @Test
    void blocksNewInquiriesOnCompletedPostsAndKeepsExistingRoomsUsable() throws Exception {
        long sellerId = createUser();
        long buyerId = createUser();
        long newBuyerId = createUser();
        long postId = posts.create(sellerId, "머그컵", "판매합니다", 1000L);
        long roomId = inquiries.inquire(postId, buyerId, "판매 중인가요?");
        String message = """
                {"postId":%d,"content":"추가로 문의합니다."}
                """.formatted(postId);

        assertNull(inquiries.findRoom(postId, newBuyerId));
        posts.changeStatus(postId, sellerId, PostStatus.COMPLETED);

        mockMvc.perform(post("/inquiries").with(oidcLogin().oidcUser(member(newBuyerId))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(message))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("POST_STATUS_CONFLICT"))
                .andExpect(jsonPath("$.message").value("거래가 완료된 게시글에는 새 문의를 보낼 수 없습니다."));
        assertNull(inquiries.findRoom(postId, newBuyerId));

        mockMvc.perform(get("/inquiries/by-post/{postId}", postId).with(oidcLogin().oidcUser(member(buyerId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roomId").value(roomId));
        mockMvc.perform(post("/inquiries").with(oidcLogin().oidcUser(member(buyerId))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(message))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roomId").value(roomId));
        assertEquals("추가로 문의합니다.", inquiries.messages(roomId, buyerId).getLast().content());
    }

    @Test
    void blocksContactAcrossPostsWhileAllowingExistingReservationCancellation() throws Exception {
        long seller = createUser();
        long buyer = createUser();
        long outsider = createUser();
        long postId = posts.create(seller, "머그컵", "판매합니다", 1000L);
        long otherPostId = posts.create(seller, "책장", "판매합니다", 2000L);
        long room = inquiries.inquire(postId, buyer, "구매 문의");
        changeReservation(room, seller, InquiryService.ReservationAction.CONFIRM,
                Instant.now().plus(1, ChronoUnit.DAYS), "역 앞");

        mockMvc.perform(put("/inquiries/{id}/contact-block", room)
                        .with(oidcLogin().oidcUser(member(outsider))).with(csrf()))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/inquiries/{id}/contact-block", room)
                        .with(oidcLogin().oidcUser(member(seller))).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/inquiries/{id}/messages", room)
                        .with(oidcLogin().oidcUser(member(buyer))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"content":"새 메시지"}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INQUIRY_CONTACT_BLOCKED"));
        assertThrows(InquiryContactBlocks.ContactBlockedException.class,
                () -> inquiries.inquire(otherPostId, buyer, "다른 글 문의"));
        assertThrows(InquiryContactBlocks.ContactBlockedException.class,
                () -> inquiries.send(room, seller, "판매자도 전송할 수 없음"));
        assertNull(inquiries.findRoom(otherPostId, buyer));

        long version = inquiries.reservation(room, buyer).buyerCancellationVersion();
        inquiries.changeReservation(room, buyer, InquiryService.ReservationAction.CANCEL, version, null, null);
        assertEquals("구매자가 예약을 취소했습니다.", inquiries.messages(room, seller).getLast().content());

        inquiries.changeContactBlock(room, buyer, true);
        inquiries.changeContactBlock(room, seller, false);
        assertEquals(new InquiryService.ContactState(false, false), inquiries.contactState(room, seller));
        inquiries.changeContactBlock(room, buyer, false);
        inquiries.send(room, seller, "다시 연락할 수 있어요.");
        assertEquals("다시 연락할 수 있어요.", inquiries.messages(room, buyer).getLast().content());
    }

    @Test
    void listsAndRemovesOnlyTheSignedInMembersOutgoingBlocks() throws Exception {
        long seller = createUser();
        long buyer = createUser();
        long outsider = createUser();
        long postId = posts.create(seller, "머그컵", "판매합니다", 1000L);
        long room = inquiries.inquire(postId, buyer, "구매 문의");
        inquiries.changeContactBlock(room, seller, true);
        inquiries.changeContactBlock(room, buyer, true);

        mockMvc.perform(get("/inquiries/contact-blocks").with(oidcLogin().oidcUser(member(outsider))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(get("/inquiries/contact-blocks").with(oidcLogin().oidcUser(member(seller))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].userId").value(Long.toString(buyer)));

        mockMvc.perform(delete("/inquiries/contact-blocks/{peerId}", buyer)
                        .with(oidcLogin().oidcUser(member(outsider))).with(csrf()))
                .andExpect(status().isNoContent());
        assertEquals(new InquiryService.ContactState(true, false), inquiries.contactState(room, seller));

        mockMvc.perform(delete("/inquiries/contact-blocks/{peerId}", buyer)
                        .with(oidcLogin().oidcUser(member(seller))).with(csrf()))
                .andExpect(status().isNoContent());
        assertEquals(new InquiryService.ContactState(false, false), inquiries.contactState(room, seller));
        assertEquals(new InquiryService.ContactState(true, false), inquiries.contactState(room, buyer));
        assertEquals(List.of(), inquiries.blockedMembers(seller));
    }

    @Test
    void postStatusChangeUpdatesOnlyRoomsForThatPost() throws Exception {
        long seller = createUser();
        long buyer = createUser();
        long post = posts.create(seller, "머그컵", "판매합니다", 1000L);
        long otherPost = posts.create(seller, "책장", "판매합니다", 1000L);
        long room = inquiries.inquire(post, buyer, "머그컵 문의");
        long otherRoom = inquiries.inquire(otherPost, buyer, "책장 문의");

        var subscription = mockMvc.perform(get("/inquiries/{id}/events", room)
                        .with(oidcLogin().oidcUser(member(buyer))))
                .andExpect(request().asyncStarted()).andReturn();
        var otherSubscription = mockMvc.perform(get("/inquiries/{id}/events", otherRoom)
                        .with(oidcLogin().oidcUser(member(buyer))))
                .andExpect(request().asyncStarted()).andReturn();
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                mockMvc.perform(patch("/posts/{id}/status", post)
                                .with(oidcLogin().oidcUser(member(seller))).with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"status\":\"COMPLETED\"}"))
                        .andExpect(status().isNoContent());
            }

            assertEquals(1, changeCount(subscription.getResponse().getContentAsString()));
            assertEquals(0, changeCount(otherSubscription.getResponse().getContentAsString()));
            mockMvc.perform(get("/inquiries/{id}/reservation", room)
                            .with(oidcLogin().oidcUser(member(buyer))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.state").value("COMPLETED"));
        } finally {
            subscription.getRequest().getAsyncContext().complete();
            otherSubscription.getRequest().getAsyncContext().complete();
        }
    }

    @Test
    void countsUnreadMessagesAndFiltersRoomsBeforePagination() throws Exception {
        long seller = createUser();
        long buyer = createUser();
        long stranger = createUser();
        long mug = posts.create(seller, "머그컵", "판매합니다", 1000L);
        long shelf = posts.create(seller, "책장", "판매합니다", 1000L);
        long mugRoom = inquiries.inquire(mug, buyer, "첫 문의");
        long shelfRoom = inquiries.inquire(shelf, buyer, "책장 문의");

        var sellerUpdates = subscribeToList(seller);
        var strangerUpdates = subscribeToList(stranger);
        try {
            inquiries.send(mugRoom, buyer, "추가 문의");
            var firstPage = inquiries.rooms(seller, Long.MAX_VALUE, true);
            var first = firstPage.rooms().getFirst();
            assertEquals(mugRoom, first.id());
            assertEquals(2L, first.unreadCount());
            assertEquals(2L, firstPage.unreadRoomCount());
            assertEquals(0L, inquiries.rooms(buyer, Long.MAX_VALUE, true).unreadRoomCount());

            var older = inquiries.rooms(seller, first.lastMessageId(), true);
            assertEquals(shelfRoom, older.rooms().getFirst().id());
            assertEquals(1L, older.rooms().getFirst().unreadCount());
            assertEquals(2L, older.unreadRoomCount());

            inquiries.markRead(mugRoom, seller, first.lastMessageId());
            var unread = inquiries.rooms(seller, Long.MAX_VALUE, true);
            assertEquals(1L, unread.unreadRoomCount());
            assertEquals(1, unread.rooms().size());
            assertEquals(shelfRoom, unread.rooms().getFirst().id());
            assertEquals(2, changeCount(sellerUpdates.getResponse().getContentAsString()));
            assertEquals(0, changeCount(strangerUpdates.getResponse().getContentAsString()));
        } finally {
            sellerUpdates.getRequest().getAsyncContext().complete();
            strangerUpdates.getRequest().getAsyncContext().complete();
        }
    }

    @Test
    void reservationHistoryIsUnreadOnlyInTheSelectedRoom() throws Exception {
        long seller = createUser();
        long buyer = createUser();
        long otherBuyer = createUser();
        long post = posts.create(seller, "머그컵", "판매합니다", 1000L);
        long room = inquiries.inquire(post, buyer, "머그컵 문의");
        long otherRoom = inquiries.inquire(post, otherBuyer, "구매 문의");
        Instant time = Instant.now().truncatedTo(ChronoUnit.SECONDS).plus(1, ChronoUnit.DAYS);
        Instant newTime = time.plus(1, ChronoUnit.HOURS);

        changeReservation(room, seller, InquiryService.ReservationAction.CONFIRM, time, "역 2번 출구");
        changeReservation(room, seller, InquiryService.ReservationAction.RESCHEDULE, newTime, "역 3번 출구");
        changeReservation(room, seller, InquiryService.ReservationAction.RESCHEDULE, newTime, "역 3번 출구");
        changeReservation(room, seller, InquiryService.ReservationAction.CANCEL, null, null);
        changeReservation(room, seller, InquiryService.ReservationAction.CONFIRM, newTime, "역 3번 출구");
        changeReservation(room, seller, InquiryService.ReservationAction.COMPLETE, null, null);

        var history = inquiries.messages(room, buyer);
        assertEquals(InquiryMessage.Kind.TEXT, history.getFirst().kind());
        assertEquals(List.of(
                "판매자가 예약을 확정했습니다.",
                "판매자가 약속 시간 또는 장소를 변경했습니다.",
                "판매자가 예약을 취소했습니다.",
                "판매자가 예약을 확정했습니다.",
                "판매자가 거래를 완료했습니다."
        ), history.stream().filter(message -> message.kind() == InquiryMessage.Kind.SYSTEM)
                .map(InquiryService.Message::content).toList());
        assertEquals(1, inquiries.messages(otherRoom, otherBuyer).size());
        assertEquals(0L, inquiries.rooms(otherBuyer, Long.MAX_VALUE, true).unreadRoomCount());

        var unread = inquiries.rooms(buyer, Long.MAX_VALUE, true);
        assertEquals(1L, unread.unreadRoomCount());
        assertEquals(5L, unread.rooms().getFirst().unreadCount());
        inquiries.markRead(room, buyer, history.getLast().id());
        assertEquals(0L, inquiries.rooms(buyer, Long.MAX_VALUE, true).unreadRoomCount());
    }

    private void changeReservation(long room, long seller, InquiryService.ReservationAction action,
                                   Instant time, String place) {
        long version = inquiries.reservation(room, seller).version();
        inquiries.changeReservation(room, seller, action, version, time, place);
    }

    private org.springframework.test.web.servlet.MvcResult subscribeToList(long userId) throws Exception {
        return mockMvc.perform(get("/inquiries/events").with(oidcLogin().oidcUser(member(userId))))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();
    }

    private BrewOidcUser member(long userId) {
        var token = OidcIdToken.withTokenValue("test-token").subject(Long.toString(userId)).build();
        var user = new DefaultOidcUser(AuthorityUtils.createAuthorityList("ROLE_USER"), token);
        return new BrewOidcUser(user, new AuthenticatedUser(userId));
    }

    private long changeCount(String response) {
        return response.lines().filter("data:changed"::equals).count();
    }
}

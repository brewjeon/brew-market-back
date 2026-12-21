package com.brewmarket.post;

import com.brewmarket.BrewMarketBackApplication;
import com.brewmarket.inquiry.InquiryService;
import com.brewmarket.user.User;
import com.brewmarket.user.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

// 이전 테스트처럼 별도의 테스트용 DB를 자동으로 관리합니다.
@Testcontainers

// 실제 스프링 설정을 사용해 서비스와 저장소를 연결합니다.
@SpringBootTest(classes = BrewMarketBackApplication.class)

// 각 테스트가 끝나면 테스트에서 변경한 데이터를 되돌립니다.
@Transactional
class PostServiceTest {

    @Autowired
    private InquiryService inquiryService;

    @Autowired
    private PostDraftService postDraftService;

    @Autowired
    private HiddenPostService hiddenPosts;

    @Test
    void hidesBeforePaginationForOnlyTheMemberAndRestoresOnRequest() {
        User seller = userRepository.saveAndFlush(new User("hidden-seller@example.com", "판매자"));
        User viewer = userRepository.saveAndFlush(new User("hidden-viewer@example.com", "숨긴 회원"));
        User other = userRepository.saveAndFlush(new User("hidden-other@example.com", "다른 회원"));
        String keyword = "숨김 테스트 글";
        for (int i = 0; i < 22; i++) {
            postService.create(seller.getId(), keyword, "설명", 1000L);
        }
        long postId = postService.create(seller.getId(), keyword, "숨길 글", 1000L);

        hiddenPosts.hide(viewer.getId(), postId);
        hiddenPosts.hide(viewer.getId(), postId);
        assertEquals(1, hiddenPosts.list(viewer.getId(), null).items().size());
        assertFalse(hiddenPosts.state(other.getId(), postId).hidden());

        // 새 요청처럼 DB에서 읽어, DB가 생성한 작성 시각으로 다음 페이지를 조회한다.
        entityManager.flush();
        entityManager.clear();
        var first = postService.findPage(null, null, keyword, null, true, 1000L, 1000L,
                PostSort.PRICE_ASC, null, viewer.getId());
        assertEquals(20, first.items().size());
        var next = postService.findPage(first.nextCreatedAt(), first.nextId(), keyword, null, true, 1000L, 1000L,
                PostSort.PRICE_ASC, Long.valueOf(first.nextPrice()), viewer.getId());
        assertEquals(2, next.items().size());
        assertFalse(first.items().stream().anyMatch(post -> post.id() == postId));
        assertFalse(next.items().stream().anyMatch(post -> post.id() == postId));

        var otherPage = postService.findPage(null, null, keyword, null, true, null, null,
                PostSort.NEWEST, null, other.getId());
        assertEquals(postId, otherPage.items().getFirst().id());

        hiddenPosts.show(viewer.getId(), postId);
        var restored = postService.findPage(null, null, keyword, null, true, null, null,
                PostSort.NEWEST, null, viewer.getId());
        assertEquals(postId, restored.items().getFirst().id());
        assertEquals(0, hiddenPosts.list(viewer.getId(), null).items().size());
    }

    @Test
    void pagesOnlyTheSignedInSellersPosts() {
        User seller = userRepository.saveAndFlush(new User("my-posts@example.com", "내 글 판매자"));
        User other = userRepository.saveAndFlush(new User("other-posts@example.com", "다른 판매자"));
        long oldest = postService.create(seller.getId(), "처음 게시글", "설명", 1000L);
        for (int i = 0; i < 20; i++) {
            postService.create(seller.getId(), "게시글 " + i, "설명", 1000L);
        }
        postService.create(other.getId(), "다른 회원 글", "설명", 1000L);
        entityManager.clear();

        var first = postService.findMine(seller.getId(), null, null);
        assertEquals(20, first.items().size());
        assertEquals(true, first.hasNext());
        var next = postService.findMine(seller.getId(), first.nextCreatedAt(), first.nextId());
        assertEquals(java.util.List.of(oldest), next.items().stream().map(PostSummaryResponse::id).toList());
        assertFalse(next.hasNext());
    }

    @Test
    void refusesSixthDraftAfterLockingSeller() {
        User seller = userRepository.saveAndFlush(new User("draft-limit@example.com", "임시저장 판매자"));
        var request = new DraftSaveRequest("임시 제목", null, null);
        for (int i = 0; i < 5; i++) {
            postDraftService.save(seller.getId(), null, request, java.util.List.of(), java.util.List.of());
        }

        var error = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> postDraftService.save(seller.getId(), null, request, java.util.List.of(), java.util.List.of()));
        assertEquals(409, error.getStatusCode().value());
    }

    @Test
    void keepsReadProgressSeparateAndIgnoresOlderAcknowledgements() {
        User seller = userRepository.saveAndFlush(new User("read-seller@example.com", "판매자"));
        User buyer = userRepository.saveAndFlush(new User("read-buyer@example.com", "구매자"));
        Long postId = postService.create(seller.getId(), "머그컵", "판매합니다", 1000L);
        long roomId = inquiryService.inquire(postId, buyer.getId(), "문의합니다");
        long first = inquiryService.messages(roomId, buyer.getId()).getFirst().id();
        assertFalse(inquiryService.rooms(buyer.getId(), Long.MAX_VALUE).rooms().getFirst().unread());
        assertEquals(true, inquiryService.rooms(seller.getId(), Long.MAX_VALUE).rooms().getFirst().unread());

        inquiryService.send(roomId, seller.getId(), "가능합니다");
        long reply = inquiryService.messages(roomId, buyer.getId()).getLast().id();
        inquiryService.send(roomId, seller.getId(), "내일 어떠세요?");
        long latest = inquiryService.messages(roomId, buyer.getId()).getLast().id();

        inquiryService.markRead(roomId, buyer.getId(), reply);
        assertEquals(true, inquiryService.rooms(buyer.getId(), Long.MAX_VALUE).rooms().getFirst().unread());
        inquiryService.markRead(roomId, buyer.getId(), latest);
        inquiryService.markRead(roomId, buyer.getId(), first);

        assertEquals(latest, inquiryService.peerLastReadId(roomId, seller.getId()));
        assertEquals(0L, inquiryService.peerLastReadId(roomId, buyer.getId()));
        assertFalse(inquiryService.rooms(buyer.getId(), Long.MAX_VALUE).rooms().getFirst().unread());
        assertEquals(true, inquiryService.rooms(seller.getId(), Long.MAX_VALUE).rooms().getFirst().unread());
    }

    @Test
    void keepsConversationAfterListingIsDeleted() {
        User seller = userRepository.saveAndFlush(new User("inquiry-seller@example.com", "판매자"));
        User buyer = userRepository.saveAndFlush(new User("inquiry-buyer@example.com", "구매자"));
        Long postId = postService.create(seller.getId(), "머그컵", "판매합니다", 1000L);
        long roomId = inquiryService.inquire(postId, buyer.getId(), "문의합니다");

        postService.delete(postId, seller.getId());

        var room = inquiryService.rooms(buyer.getId(), Long.MAX_VALUE).rooms().getFirst();
        assertEquals(roomId, room.id());
        assertEquals(null, room.postId());
        assertEquals("머그컵", room.title());
        assertEquals("문의합니다", inquiryService.messages(roomId, buyer.getId()).getFirst().content());
    }

    @Test
    void searchesWholeTitleTextAndKeepsKeywordOnNextPage() {
        User seller = userRepository.saveAndFlush(new User("search@example.com", "검색판매자"));

        for (int i = 0; i < 23; i++) {
            postRepository.saveAndFlush(new Post(seller.getId(), "머그컵 " + i, "설명", 1000L));
        }

        postRepository.saveAndFlush(new Post(seller.getId(), "머리 빗", "머그컵", 1000L));

        Post deleted = postRepository.saveAndFlush(new Post(seller.getId(), "머그컵 삭제", "설명", 1000L));

        postService.delete(deleted.getId(), seller.getId());
        postRepository.flush();
        entityManager.clear();

        PostPageResponse first = postService.findPage(null, null, " 머그 ");

        assertEquals(20, first.items().size());
        assertEquals(true, first.hasNext());

        PostPageResponse next = postService.findPage(first.nextCreatedAt(), first.nextId(), "머그");

        assertEquals(3, next.items().size());
        assertFalse(next.hasNext());
        assertEquals(0, postService.findPage(null, null, "없는검색어").items().size());
        assertEquals(0, postService.findPage(null, null, "%").items().size());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> postService.findPage(null, null, "가".repeat(101)));
    }

    @Test
    void keepsOnlyForSalePostsOnTheFirstAndNextSearchPages() {
        User seller = userRepository.saveAndFlush(new User("for-sale-search@example.com", "판매 상태 검색 판매자"));
        String keyword = "자전거";

        Post reserved = new Post(seller.getId(), "자전거 예약 중", "설명", 1000L);
        reserved.changeStatus(PostStatus.RESERVED);
        postRepository.saveAndFlush(reserved);
        Post oldestForSale = postRepository.saveAndFlush(new Post(seller.getId(), "자전거 첫 게시글", "설명", 1000L));

        for (int i = 0; i < 20; i++) {
            postRepository.saveAndFlush(new Post(seller.getId(), "자전거 " + i, "설명", 1000L));
        }

        Post completed = new Post(seller.getId(), "자전거 거래 완료", "설명", 1000L);
        completed.changeStatus(PostStatus.COMPLETED);
        postRepository.saveAndFlush(completed);
        entityManager.clear();

        var first = postService.findPage(null, null, keyword, null, true);
        assertEquals(20, first.items().size());
        assertEquals(true, first.hasNext());
        assertEquals(java.util.Set.of(PostStatus.FOR_SALE),
                first.items().stream().map(PostSummaryResponse::status).collect(java.util.stream.Collectors.toSet()));

        var next = postService.findPage(first.nextCreatedAt(), first.nextId(), keyword, null, true);
        assertEquals(java.util.List.of(oldestForSale.getId()), next.items().stream().map(PostSummaryResponse::id).toList());
        assertFalse(next.hasNext());

        var unfiltered = postService.findPage(null, null, keyword);
        assertEquals(completed.getId(), unfiltered.items().getFirst().id());
    }

    @Test
    void priceSearchKeepsEqualPricePostsAcrossThePageBoundary() {
        User seller = userRepository.saveAndFlush(new User("price-search@example.com", "가격 검색 판매자"));
        String keyword = "가격검색 머그컵";
        postRepository.saveAndFlush(new Post(seller.getId(), keyword, "예산 미만", 500L));
        postRepository.saveAndFlush(new Post(seller.getId(), keyword, "예산 초과", 3500L));
        Post cheapest = postRepository.saveAndFlush(new Post(seller.getId(), keyword, "하한", 1000L));
        for (int i = 0; i < 21; i++) {
            postRepository.saveAndFlush(new Post(seller.getId(), keyword, "동일 가격", 2000L));
        }
        Post dearest = postRepository.saveAndFlush(new Post(seller.getId(), keyword, "상한", 3000L));
        entityManager.clear();

        for (PostSort sort : java.util.List.of(PostSort.PRICE_ASC, PostSort.PRICE_DESC)) {
            var first = postService.findPage(null, null, keyword, null, true, 1000L, 3000L, sort, null);
            var next = postService.findPage(first.nextCreatedAt(), first.nextId(), keyword, null, true,
                    1000L, 3000L, sort, Long.valueOf(first.nextPrice()));

            assertEquals(20, first.items().size());
            assertEquals("2000", first.nextPrice());
            assertEquals(sort == PostSort.PRICE_ASC ? cheapest.getId() : dearest.getId(), first.items().getFirst().id());
            assertEquals(sort == PostSort.PRICE_ASC ? dearest.getId() : cheapest.getId(), next.items().getLast().id());
            assertEquals(3, next.items().size());
            assertFalse(next.hasNext());
            assertEquals(23, java.util.stream.Stream.concat(first.items().stream(), next.items().stream())
                    .map(PostSummaryResponse::id).distinct().count());
        }
    }

    @Test
    void pagesWithoutDuplicatesEvenWhenCursorPostIsDeleted() {
        User seller = userRepository.saveAndFlush(new User("paging@example.com", "목록판매자"));
        // 같은 트랜잭션의 생성 시각이 같아도 번호로 순서를 구분한다.
        for (int i = 0; i < 25; i++) {
            postRepository.saveAndFlush(new Post(seller.getId(), "목록 " + i, "설명", 1000L));
        }
        entityManager.clear();
        PostPageResponse first = postService.findPage(null, null);
        assertEquals(20, first.items().size());
        assertEquals(true, first.hasNext());
        postService.delete(first.nextId(), seller.getId());
        postRepository.flush();
        PostPageResponse next = postService.findPage(first.nextCreatedAt(), first.nextId());
        assertEquals(5, next.items().size());
        assertFalse(next.hasNext());
        assertEquals(null, next.nextId());
        var ids = first.items().stream().map(PostSummaryResponse::id).collect(java.util.stream.Collectors.toSet());
        assertFalse(next.items().stream().anyMatch(post -> ids.contains(post.id())));
    }

    @Test
    void rejectsIncompletePageCursor() {
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> postService.findPage(null, 1L));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> postService.findPage(java.time.Instant.now(), null));
    }

    // 이 테스트 클래스에서 사용할 PostgreSQL 컨테이너입니다.
    @Container

    // 컨테이너의 DB 접속 정보를 스프링에 연결합니다.
    @ServiceConnection
    static PostgreSQLContainer database = new PostgreSQLContainer(
            DockerImageName.parse("postgis/postgis:17-3.5")
                    .asCompatibleSubstituteFor("postgres")
    );

    // 준비 단계에서 판매자를 저장할 때 사용합니다.
    @Autowired
    private UserRepository userRepository;

    // 이번 테스트에서 실제로 실행할 대상입니다.
    @Autowired
    private PostService postService;

    // 서비스가 저장한 결과를 다시 읽어 확인할 때 사용합니다.
    @Autowired
    private PostRepository postRepository;

    // 메모리에서 관리하던 객체를 분리하고 DB를 재조회하기 위해 사용합니다.
    @PersistenceContext
    private EntityManager entityManager;

    @Test
    void returnsDetailForExistingPost() {
        User seller = userRepository.saveAndFlush(
                new User("detail@example.com", "상세판매자")
        );
        Post saved = postRepository.saveAndFlush(
                new Post(seller.getId(), "머그컵", "사용하지 않는 컵입니다.", 3000L)
        );
        Long postId = saved.getId();
        // 메모리에 남은 객체가 아니라 DB에 저장된 정보와 생성 시각을 조회
        entityManager.clear();

        PostDetailResponse response = postService.findDetail(postId, null);
        assertFalse(response.canManage());
        assertEquals(true, postService.findDetail(postId, seller.getId()).canManage());
        User other = userRepository.saveAndFlush(new User("detail-other@example.com", "다른회원"));
        assertFalse(postService.findDetail(postId, other.getId()).canManage());

        assertEquals(postId, response.id());
        assertEquals("머그컵", response.title());
        assertEquals("사용하지 않는 컵입니다.", response.description());
        assertEquals(Long.valueOf(3000L), response.price());
        assertEquals(PostStatus.FOR_SALE, response.status());
        assertNotNull(response.createdAt());
        assertEquals(postRepository.findById(postId).orElseThrow().getCreatedAt(), response.createdAt());
    }

    @Test
    void throwsPostNotFoundWhenPostDoesNotExist() {
        Long missingPostId = 999999L;
        assertFalse(postRepository.existsById(missingPostId));

        assertThrows(PostNotFoundException.class, () -> postService.findDetail(missingPostId, null));
    }

    @Test
    void createsPostForExistingSeller() {
        // 준비: 실제로 존재하는 판매자를 만듭니다.
        User seller = userRepository.saveAndFlush(
                new User("seller@example.com", "판매자")
        );

        Long sellerId = seller.getId();

        // 실행: 저장소가 아니라 서비스를 호출합니다.
        // 회원 확인과 게시글 생성·저장을 서비스가 수행하게 합니다.
        Long postId = postService.create(
                sellerId,
                "원목 의자 판매합니다",
                "직접 사용하던 의자입니다. 동네에서 거래하고 싶습니다.",
                15000L
        );

        // 서비스가 저장된 게시글의 ID를 반환했는지 확인합니다.
        assertNotNull(postId);

        // 기존 객체의 관리 상태를 비웁니다. DB 데이터를 삭제하지 않습니다.
        // 서비스 안의 saveAndFlush로 저장 SQL은 이미 반영된 상태입니다.
        entityManager.clear();

        // 반환받은 ID로 실제 저장 결과를 읽습니다.
        // 결과가 없다면 예외가 발생하여 테스트가 실패합니다.
        Post found = postRepository.findById(postId).orElseThrow();

        // 검증: 기대한 판매자와 게시글 정보가 저장되었는지 확인합니다.
        assertEquals(sellerId, found.getSellerId());
        assertEquals("원목 의자 판매합니다", found.getTitle());
        assertEquals(
                "직접 사용하던 의자입니다. 동네에서 거래하고 싶습니다.",
                found.getDescription()
        );
        assertEquals(Long.valueOf(15000L), found.getPrice());

        // 새 게시글은 예약·완료 상태가 아니라 판매 중이어야 합니다.
        assertEquals(PostStatus.FOR_SALE, found.getStatus());

        // DB가 만든 생성 시각도 재조회되는지 확인합니다.
        assertNotNull(found.getCreatedAt());
    }

    @Test
    void rejectsPostWhenSellerDoesNotExist() {
        // 준비: 양수이지만 실제로는 존재하지 않는 회원 ID를 사용합니다.
        Long nonexistentSellerId = 999999L;

        // "큰 숫자이니 없을 것"이라고 추측하지 않고 준비 조건을 확인합니다.
        assertFalse(userRepository.existsById(nonexistentSellerId));

        // 실행: 나머지 입력은 정상으로 맞춰 판매자 존재 여부만 검증합니다.
        // assertThrows는 예상한 예외가 발생하면 그 예외 객체를 반환합니다.
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> postService.create(
                        nonexistentSellerId,
                        "원목 의자 판매합니다",
                        "상태가 양호한 의자입니다.",
                        15000L
                )
        );

        // 검증: 다른 입력 오류가 아니라, 없는 판매자 때문에 거부됐는지 확인합니다.
        assertEquals(
                "존재하지 않는 판매자입니다.",
                exception.getMessage()
        );
    }

    @Test
    void createsPostWithZeroPrice() {
        User seller = userRepository.saveAndFlush(
                new User("sharing@example.com", "나눔회원")
        );

        Long sellerId = seller.getId();

        Long postId = postService.create(
                sellerId,
                "원목 의자 나눔합니다",
                "직접 가져가실 이웃에게 무료로 드립니다.",
                0L
        );

        assertNotNull(postId);

        entityManager.clear();

        Post found = postRepository.findById(postId).orElseThrow();

        assertEquals(sellerId, found.getSellerId());
        assertEquals(Long.valueOf(0L), found.getPrice());

        assertEquals(PostStatus.FOR_SALE, found.getStatus());
    }
}

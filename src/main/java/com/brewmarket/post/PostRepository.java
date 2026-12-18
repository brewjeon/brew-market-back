package com.brewmarket.post;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PostRepository extends JpaRepository<Post, Long> {
    @Query("""
            select p from Post p where p.deletedAt is null
            and (:viewerId is null or not exists (
                select h.id from HiddenPost h where h.userId = :viewerId and h.post.id = p.id
            ))
            and (:keyword = '' or locate(lower(:keyword), lower(p.title)) > 0)
            and (:neighborhoodId is null or p.neighborhoodId = :neighborhoodId)
            and (:forSaleOnly = false or p.status = com.brewmarket.post.PostStatus.FOR_SALE)
            and (:minPrice is null or p.price >= :minPrice)
            and (:maxPrice is null or p.price <= :maxPrice)
            and (:firstPage = true
                 or (:priceAscending = true and p.price > :beforePrice)
                 or (:priceDescending = true and p.price < :beforePrice)
                 or (((:priceAscending = false and :priceDescending = false) or p.price = :beforePrice)
                     and (p.createdAt < :beforeTime or (p.createdAt = :beforeTime and p.id < :beforeId))))
            """)
    List<Post> searchPage(
            @Param("viewerId") Long viewerId,
            @Param("keyword") String keyword,
            @Param("neighborhoodId") Long neighborhoodId,
            @Param("forSaleOnly") boolean forSaleOnly,
            @Param("minPrice") Long minPrice,
            @Param("maxPrice") Long maxPrice,
            @Param("priceAscending") boolean priceAscending,
            @Param("priceDescending") boolean priceDescending,
            @Param("firstPage") boolean firstPage,
            @Param("beforePrice") Long beforePrice,
            @Param("beforeTime") Instant beforeTime,
            @Param("beforeId") Long beforeId,
            Pageable pageable
    );

    List<Post> findBySellerIdAndDeletedAtIsNullOrderByCreatedAtDescIdDesc(Long sellerId, Pageable limit);

    @Query("""
            select p from Post p where p.sellerId = :sellerId and p.deletedAt is null
            and (p.createdAt < :beforeTime or (p.createdAt = :beforeTime and p.id < :beforeId))
            order by p.createdAt desc, p.id desc
            """)
    List<Post> findNextMine(
            @Param("sellerId") Long sellerId,
            @Param("beforeTime") Instant beforeTime,
            @Param("beforeId") Long beforeId,
            Pageable limit
    );

    // DB에서 최신 20개만 조회하고, 생성 시각이 같으면 번호가 큰 글을 먼저 가져옴
    List<Post> findTop20ByDeletedAtIsNullOrderByCreatedAtDescIdDesc();

    Optional<Post> findByIdAndDeletedAtIsNull(Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Post p where p.id = :id")
    Optional<Post> findByIdForUpdate(@Param("id") long id);
}

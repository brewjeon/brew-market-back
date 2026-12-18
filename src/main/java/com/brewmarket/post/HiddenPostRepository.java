package com.brewmarket.post;

import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface HiddenPostRepository extends JpaRepository<HiddenPost, Long> {
    boolean existsByUserIdAndPost_Id(long userId, long postId);

    @Modifying
    @Query(value = """
            INSERT INTO brew_market.hidden_posts (user_id, post_id)
            SELECT :userId, id FROM brew_market.posts
            WHERE id = :postId AND deleted_at IS NULL AND seller_id <> :userId
            ON CONFLICT (user_id, post_id) DO NOTHING
            """, nativeQuery = true)
    int addIfAbsent(@Param("userId") long userId, @Param("postId") long postId);

    @Modifying
    @Query("delete from HiddenPost h where h.userId = :userId and h.post.id = :postId")
    void remove(@Param("userId") long userId, @Param("postId") long postId);

    @Query("""
            select h from HiddenPost h join fetch h.post p
            where h.userId = :userId and p.deletedAt is null and h.id < :beforeId
            order by h.id desc
            """)
    List<HiddenPost> findPage(@Param("userId") long userId, @Param("beforeId") long beforeId, Pageable limit);
}

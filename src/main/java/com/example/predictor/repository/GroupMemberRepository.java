package com.example.predictor.repository;

import com.example.predictor.domain.GroupMember;
import com.example.predictor.domain.GroupMemberId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface GroupMemberRepository extends JpaRepository<GroupMember, GroupMemberId> {

    @Query("select m from GroupMember m join fetch m.group "
            + "where m.id.groupId = :groupId and m.id.userId = :userId")
    Optional<GroupMember> findMembership(@Param("groupId") Long groupId, @Param("userId") Long userId);

    @Query("select m from GroupMember m join fetch m.user "
            + "where m.id.groupId = :groupId order by m.joinedAt, m.id.userId")
    List<GroupMember> findAllWithUser(@Param("groupId") Long groupId);

    @Query("select m from GroupMember m join fetch m.group g "
            + "where m.id.userId = :userId order by g.name")
    List<GroupMember> findAllOfUser(@Param("userId") Long userId);

    @Query("select count(m) from GroupMember m where m.id.groupId = :groupId")
    long countInGroup(@Param("groupId") Long groupId);

    /** Кто в группе всегда играет вне конкурса: шаурма их не касается ни в одном туре. */
    @Query("select m.id.userId from GroupMember m "
            + "where m.id.groupId = :groupId and m.alwaysExhibition = true")
    List<Long> findAlwaysExhibition(@Param("groupId") Long groupId);

    /** Владеет ли человек хоть одной группой: справочник команд меняют только владельцы. */
    @Query("select count(m) > 0 from GroupMember m "
            + "where m.id.userId = :userId and m.role = com.example.predictor.domain.GroupRole.OWNER")
    boolean ownsAnyGroup(@Param("userId") Long userId);
}

package com.example.hr_management_backend.features.banners;

import com.example.hr_management_backend.features.banners.dto.BannerCommentDto;
import com.example.hr_management_backend.features.banners.dto.BannerCommentThreadDto;
import com.example.hr_management_backend.features.banners.dto.CreateCommentRequest;
import com.example.hr_management_backend.features.banners.model.Banner;
import com.example.hr_management_backend.features.banners.model.BannerCategory;
import com.example.hr_management_backend.features.banners.model.BannerReactionType;
import com.example.hr_management_backend.features.banners.repository.BannerCommentReactionRepository;
import com.example.hr_management_backend.features.banners.repository.BannerCommentRepository;
import com.example.hr_management_backend.features.banners.repository.BannerRepository;
import com.example.hr_management_backend.features.banners.service.BannerCommentService;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
public class BannerCommentServiceTest {

    @Autowired
    private BannerCommentService bannerCommentService;

    @Autowired
    private BannerCommentRepository bannerCommentRepository;

    @Autowired
    private BannerCommentReactionRepository bannerCommentReactionRepository;

    @Autowired
    private BannerRepository bannerRepository;

    @Autowired
    private EmployeeRepository employeeRepository;

    private Banner testBanner;
    private Employee empAlice;
    private Employee empBob;
    private Employee empCharlie;

    @BeforeEach
    void setUp() {
        bannerCommentReactionRepository.deleteAll();
        bannerCommentRepository.deleteAll();

        // Create or get employees
        empAlice = employeeRepository.findByEmail("alice.test@company.com")
                .orElseGet(() -> employeeRepository.save(Employee.builder()
                        .firstName("Alice")
                        .lastName("Smith")
                        .email("alice.test@company.com")
                        .department("Engineering")
                        .designation("Staff Engineer")
                        .role("EMPLOYEE")
                        .employeeCode("EMP_TEST_ALICE")
                        .build()));

        empBob = employeeRepository.findByEmail("bob.test@company.com")
                .orElseGet(() -> employeeRepository.save(Employee.builder()
                        .firstName("Bob")
                        .lastName("Jones")
                        .email("bob.test@company.com")
                        .department("Design")
                        .designation("UI Lead")
                        .role("EMPLOYEE")
                        .employeeCode("EMP_TEST_BOB")
                        .build()));

        empCharlie = employeeRepository.findByEmail("charlie.test@company.com")
                .orElseGet(() -> employeeRepository.save(Employee.builder()
                        .firstName("Charlie")
                        .lastName("Admin")
                        .email("charlie.test@company.com")
                        .department("HR")
                        .designation("HR Director")
                        .role("ADMIN")
                        .systemRole("ADMIN")
                        .employeeCode("EMP_TEST_CHARLIE")
                        .build()));

        // Create test banner
        testBanner = bannerRepository.save(Banner.builder()
                .title("Test Company Celebration")
                .category(BannerCategory.CELEBRATION)
                .startDate(LocalDateTime.now().minusDays(1))
                .expiryDate(LocalDateTime.now().plusDays(5))
                .createdByEmail("admin@company.com")
                .build());
    }

    @Test
    @DisplayName("Should successfully add top-level comment and nested reply")
    void testAddCommentAndReply() {
        CreateCommentRequest parentReq = CreateCommentRequest.builder()
                .content("Congratulations on the launch team! 🎉")
                .build();

        BannerCommentDto parent = bannerCommentService.addComment(testBanner.getId(), parentReq, empAlice.getId());
        assertNotNull(parent.getId());
        assertEquals("Alice Smith", parent.getAuthorName());
        assertEquals("Engineering", parent.getAuthorDepartment());
        assertEquals("Congratulations on the launch team! 🎉", parent.getContent());
        assertNull(parent.getParentCommentId());

        CreateCommentRequest replyReq = CreateCommentRequest.builder()
                .parentCommentId(parent.getId())
                .content("Thanks Alice! Couldn't have done it without engineering.")
                .build();

        BannerCommentDto reply = bannerCommentService.addComment(testBanner.getId(), replyReq, empBob.getId());
        assertNotNull(reply.getId());
        assertEquals(parent.getId(), reply.getParentCommentId());
        assertEquals("Bob Jones", reply.getAuthorName());

        // Verify thread retrieval
        BannerCommentThreadDto thread = bannerCommentService.getThread(testBanner.getId(), empAlice.getId(), "LATEST");
        assertEquals(2, thread.getTotalComments());
        assertEquals(1, thread.getComments().size()); // 1 top-level
        assertEquals(1, thread.getComments().get(0).getReplies().size()); // 1 nested reply
        assertEquals(reply.getId(), thread.getComments().get(0).getReplies().get(0).getId());
    }

    @Test
    @DisplayName("Sorting verification: LATEST, OLDEST, MOST_LIKED, and pinned precedence")
    void testSortingAndPinning() {
        // Comment 1: Alice
        BannerCommentDto c1 = bannerCommentService.addComment(testBanner.getId(),
                CreateCommentRequest.builder().content("First comment").build(), empAlice.getId());

        // Comment 2: Bob (Reacted by Alice & Charlie -> 2 likes)
        BannerCommentDto c2 = bannerCommentService.addComment(testBanner.getId(),
                CreateCommentRequest.builder().content("Second comment with high reactions").build(), empBob.getId());
        bannerCommentService.toggleReaction(c2.getId(), BannerReactionType.LOVE, empAlice.getId(), "add");
        bannerCommentService.toggleReaction(c2.getId(), BannerReactionType.CLAP, empCharlie.getId(), "add");

        // Comment 3: Charlie (Pinned)
        BannerCommentDto c3 = bannerCommentService.addComment(testBanner.getId(),
                CreateCommentRequest.builder().content("Third comment, will be pinned").build(), empCharlie.getId());
        bannerCommentService.togglePin(c3.getId(), empCharlie.getId(), empCharlie.getEmail());

        // Verify LATEST sort: Pinned comment c3 should be FIRST despite c2 or c1
        BannerCommentThreadDto threadLatest = bannerCommentService.getThread(testBanner.getId(), empAlice.getId(), "LATEST");
        assertEquals(3, threadLatest.getComments().size());
        assertEquals(c3.getId(), threadLatest.getComments().get(0).getId()); // Pinned always first!
        assertTrue(threadLatest.getComments().get(0).getIsPinned());

        // Verify MOST_LIKED sort: Pinned comment c3 first, then c2 (2 reactions), then c1 (0 reactions)
        BannerCommentThreadDto threadLiked = bannerCommentService.getThread(testBanner.getId(), empAlice.getId(), "MOST_LIKED");
        assertEquals(c3.getId(), threadLiked.getComments().get(0).getId());
        assertEquals(c2.getId(), threadLiked.getComments().get(1).getId());
        assertEquals(2, threadLiked.getComments().get(1).getTotalReactions());
        assertEquals(c1.getId(), threadLiked.getComments().get(2).getId());

        // Verify OLDEST sort: Pinned first, then c1, then c2
        BannerCommentThreadDto threadOldest = bannerCommentService.getThread(testBanner.getId(), empAlice.getId(), "OLDEST");
        assertEquals(c3.getId(), threadOldest.getComments().get(0).getId());
        assertEquals(c1.getId(), threadOldest.getComments().get(1).getId());
        assertEquals(c2.getId(), threadOldest.getComments().get(2).getId());
    }

    @Test
    @DisplayName("Tombstone soft deletion if comment has child replies; hard deletion if leaf")
    void testTombstoneAndHardDelete() {
        BannerCommentDto parent = bannerCommentService.addComment(testBanner.getId(),
                CreateCommentRequest.builder().content("Parent comment to be deleted").build(), empAlice.getId());

        BannerCommentDto child = bannerCommentService.addComment(testBanner.getId(),
                CreateCommentRequest.builder().parentCommentId(parent.getId()).content("Important reply").build(), empBob.getId());

        // Delete parent -> should soft delete as tombstone because child exists
        bannerCommentService.deleteComment(parent.getId(), empAlice.getId(), empAlice.getEmail());

        BannerCommentThreadDto thread = bannerCommentService.getThread(testBanner.getId(), empAlice.getId(), "LATEST");
        assertEquals(1, thread.getComments().size());
        BannerCommentDto deletedParent = thread.getComments().get(0);
        assertTrue(deletedParent.getIsDeleted());
        assertEquals("This comment was deleted.", deletedParent.getContent());
        assertEquals(1, deletedParent.getReplies().size());
        assertEquals("Important reply", deletedParent.getReplies().get(0).getContent());

        // Delete child leaf -> should hard delete
        bannerCommentService.deleteComment(child.getId(), empBob.getId(), empBob.getEmail());
        assertFalse(bannerCommentRepository.existsById(child.getId()));
    }

    @Test
    @DisplayName("Reaction toggling increments/decrements counts and persists user reaction set")
    void testReactionToggling() {
        BannerCommentDto comment = bannerCommentService.addComment(testBanner.getId(),
                CreateCommentRequest.builder().content("Great announcement!").build(), empAlice.getId());

        // Alice adds LOVE
        BannerCommentDto reacted = bannerCommentService.toggleReaction(comment.getId(), BannerReactionType.LOVE, empAlice.getId(), "add");
        assertEquals(1, reacted.getTotalReactions());
        assertTrue(reacted.getUserReactions().contains("LOVE"));
        assertEquals(1L, reacted.getReactionCounts().get("LOVE"));

        // Alice removes LOVE
        BannerCommentDto unreacted = bannerCommentService.toggleReaction(comment.getId(), BannerReactionType.LOVE, empAlice.getId(), "remove");
        assertEquals(0, unreacted.getTotalReactions());
        assertFalse(unreacted.getUserReactions().contains("LOVE"));
    }

    @Test
    @DisplayName("Authorization and deleted comment invariant enforcement")
    void testAuthorizationAndDeletedInvariants() {
        // Alice posts a comment
        BannerCommentDto comment = bannerCommentService.addComment(testBanner.getId(),
                CreateCommentRequest.builder().content("Alice's confidential thought").build(), empAlice.getId());

        // Bob (unprivileged non-owner) attempts to delete Alice's comment -> AccessDeniedException
        assertThrows(org.springframework.security.access.AccessDeniedException.class, () -> {
            bannerCommentService.deleteComment(comment.getId(), empBob.getId(), empBob.getEmail(), false);
        });

        // Add a child reply so deleting creates a tombstone
        BannerCommentDto reply = bannerCommentService.addComment(testBanner.getId(),
                CreateCommentRequest.builder().parentCommentId(comment.getId()).content("Bob's reply").build(), empBob.getId());

        // Charlie (Admin/HR, privileged) deletes Alice's comment -> Should succeed
        bannerCommentService.deleteComment(comment.getId(), empCharlie.getId(), empCharlie.getEmail(), true);

        // Comment is now soft deleted (tombstone)
        // 1. Attempting to reply to a deleted comment should throw IllegalArgumentException
        assertThrows(IllegalArgumentException.class, () -> {
            bannerCommentService.addComment(testBanner.getId(),
                    CreateCommentRequest.builder().parentCommentId(comment.getId()).content("Replying to deleted").build(), empBob.getId());
        });

        // 2. Attempting to react to a deleted comment should throw IllegalArgumentException
        assertThrows(IllegalArgumentException.class, () -> {
            bannerCommentService.toggleReaction(comment.getId(), BannerReactionType.LIKE, empBob.getId(), "add");
        });

        // 3. Attempting to pin a deleted comment should throw IllegalArgumentException
        assertThrows(IllegalArgumentException.class, () -> {
            bannerCommentService.togglePin(comment.getId(), empCharlie.getId(), empCharlie.getEmail());
        });
    }
}

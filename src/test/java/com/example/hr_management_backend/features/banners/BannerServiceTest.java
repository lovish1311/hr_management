package com.example.hr_management_backend.features.banners;

import com.example.hr_management_backend.features.banners.dto.BannerDto;
import com.example.hr_management_backend.features.banners.dto.CreateBannerRequest;
import com.example.hr_management_backend.features.banners.dto.UpdateBannerRequest;
import com.example.hr_management_backend.features.banners.model.BannerCategory;
import com.example.hr_management_backend.features.banners.repository.BannerRepository;
import com.example.hr_management_backend.features.banners.service.BannerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
public class BannerServiceTest {

    @Autowired
    private BannerService bannerService;

    @Autowired
    private BannerRepository bannerRepository;

    @Autowired
    private com.example.hr_management_backend.features.banners.repository.BannerReactionRepository bannerReactionRepository;

    @Autowired
    private com.example.hr_management_backend.features.employees.repository.EmployeeRepository employeeRepository;

    @Autowired
    private com.example.hr_management_backend.features.banners.service.BannerLifecycleService bannerLifecycleService;

    @Autowired
    private com.example.hr_management_backend.features.notifications.repository.OutboxNotificationRepository outboxNotificationRepository;

    @BeforeEach
    void setUp() {
        outboxNotificationRepository.deleteAll();
        bannerReactionRepository.deleteAll();
        bannerRepository.deleteAll();
    }

    @Test
    @DisplayName("HTML tags are cleanly stripped to prevent Stored XSS while preserving text and emojis")
    void testCreateBanner_SanitizesHtmlTagsAndValidatesUrls() {
        LocalDateTime now = LocalDateTime.now();
        CreateBannerRequest request = CreateBannerRequest.builder()
                .title("<script>alert('xss')</script>Annual Tech Summit <b>2026</b> 🚀")
                .subtitle("<i>Join us</i> for exciting tech talks & prizes! 🏆")
                .category(BannerCategory.OFFICE_EVENT)
                .imageUrl("https://images.unsplash.com/photo-1540575467063-178a50c2df87")
                .actionUrl("https://company.internal/events/tech-summit")
                .actionButtonText("<marquee>RSVP Now</marquee>")
                .backgroundGradient("linear-gradient(135deg, #6366F1, #EC4899)")
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(3))
                .displayOrder(1)
                .isActive(true)
                .build();

        BannerDto created = bannerService.createBanner(request, "admin@company.com");
        assertNotNull(created.getId());
        assertEquals("Annual Tech Summit 2026 🚀", created.getTitle());
        assertEquals("Join us for exciting tech talks & prizes! 🏆", created.getSubtitle());
        assertEquals("RSVP Now", created.getActionButtonText());
        assertEquals("https://images.unsplash.com/photo-1540575467063-178a50c2df87", created.getImageUrl());
        assertTrue(created.isCurrentlyActive());
    }

    @Test
    @DisplayName("Dangerous URL schemes (javascript:, data:) are rejected with IllegalArgumentException")
    void testCreateBanner_RejectsDangerousUrlSchemes() {
        LocalDateTime now = LocalDateTime.now();
        CreateBannerRequest dangerousUrlRequest = CreateBannerRequest.builder()
                .title("Harmless Title")
                .category(BannerCategory.ANNOUNCEMENT)
                .imageUrl("javascript:stealCookies()")
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(1))
                .build();

        assertThrows(IllegalArgumentException.class, () ->
                bannerService.createBanner(dangerousUrlRequest, "admin@company.com")
        );
    }

    @Test
    @DisplayName("Start date must be strictly before expiry date")
    void testCreateBanner_RejectsInvalidDates() {
        LocalDateTime now = LocalDateTime.now();
        CreateBannerRequest invalidDateRequest = CreateBannerRequest.builder()
                .title("Invalid Date Event")
                .category(BannerCategory.FESTIVAL)
                .startDate(now.plusDays(2))
                .expiryDate(now.plusDays(1)) // Before start date!
                .build();

        assertThrows(IllegalArgumentException.class, () ->
                bannerService.createBanner(invalidDateRequest, "admin@company.com")
        );
    }

    @Test
    @DisplayName("Active banner query evaluates temporal window with 0ms lag (Scheduled and Expired excluded)")
    void testGetActiveBanners_TemporalWindowFiltering() {
        LocalDateTime now = LocalDateTime.now();

        // 1. Current Active Banner
        bannerService.createBanner(CreateBannerRequest.builder()
                .title("Active Banner")
                .category(BannerCategory.CELEBRATION)
                .startDate(now.minusHours(2))
                .expiryDate(now.plusHours(5))
                .displayOrder(1)
                .isActive(true)
                .build(), "admin@company.com");

        // 2. Future Scheduled Banner (not active yet)
        bannerService.createBanner(CreateBannerRequest.builder()
                .title("Future Scheduled Banner")
                .category(BannerCategory.OFFICE_EVENT)
                .startDate(now.plusHours(2))
                .expiryDate(now.plusDays(2))
                .displayOrder(2)
                .isActive(true)
                .build(), "admin@company.com");

        // 3. Expired Banner
        bannerService.createBanner(CreateBannerRequest.builder()
                .title("Expired Banner")
                .category(BannerCategory.BIRTHDAY)
                .startDate(now.minusDays(5))
                .expiryDate(now.minusHours(1))
                .displayOrder(3)
                .isActive(true)
                .build(), "admin@company.com");

        // Query active banners for employee
        List<BannerDto> active = bannerService.getActiveBanners(null);
        assertEquals(1, active.size());
        assertEquals("Active Banner", active.get(0).getTitle());
        assertTrue(active.get(0).isCurrentlyActive());

        // Management query sees all 3
        List<BannerDto> all = bannerService.getAllBannersForManagement();
        assertEquals(3, all.size());
    }

    @Test
    @DisplayName("Department targeting: Employees only see their department's banners plus global banners")
    void testGetActiveBanners_DepartmentTargeting() {
        LocalDateTime now = LocalDateTime.now();

        // Global Banner
        bannerService.createBanner(CreateBannerRequest.builder()
                .title("Global Townhall")
                .category(BannerCategory.ANNOUNCEMENT)
                .targetDepartment(null)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(1))
                .displayOrder(1)
                .build(), "admin@company.com");

        // Engineering Only
        bannerService.createBanner(CreateBannerRequest.builder()
                .title("Engineering Hackathon")
                .category(BannerCategory.OFFICE_EVENT)
                .targetDepartment("Engineering")
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(1))
                .displayOrder(2)
                .build(), "admin@company.com");

        // Sales Only
        bannerService.createBanner(CreateBannerRequest.builder()
                .title("Sales Kickoff")
                .category(BannerCategory.CELEBRATION)
                .targetDepartment("Sales")
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(1))
                .displayOrder(3)
                .build(), "admin@company.com");

        // Engineering employee: should see Global + Engineering (2 banners)
        List<BannerDto> engBanners = bannerService.getActiveBanners("Engineering");
        assertEquals(2, engBanners.size());
        assertTrue(engBanners.stream().anyMatch(b -> b.getTitle().equals("Global Townhall")));
        assertTrue(engBanners.stream().anyMatch(b -> b.getTitle().equals("Engineering Hackathon")));

        // Marketing employee: should only see Global (1 banner)
        List<BannerDto> mktBanners = bannerService.getActiveBanners("Marketing");
        assertEquals(1, mktBanners.size());
        assertEquals("Global Townhall", mktBanners.get(0).getTitle());
    }

    @Test
    @DisplayName("Enforce system concurrency cap of maximum 15 active banners")
    void testMax15ActiveBannersLimit() {
        LocalDateTime now = LocalDateTime.now();

        for (int i = 1; i <= 15; i++) {
            bannerService.createBanner(CreateBannerRequest.builder()
                    .title("Banner " + i)
                    .category(BannerCategory.ANNOUNCEMENT)
                    .startDate(now.minusHours(1))
                    .expiryDate(now.plusDays(5))
                    .displayOrder(i)
                    .build(), "admin@company.com");
        }

        // 16th active banner creation should be rejected
        CreateBannerRequest sixteenth = CreateBannerRequest.builder()
                .title("Banner 16")
                .category(BannerCategory.ANNOUNCEMENT)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(5))
                .build();

        assertThrows(IllegalStateException.class, () ->
                bannerService.createBanner(sixteenth, "admin@company.com")
        );
    }

    @Test
    @DisplayName("Optimistic locking rejects stale updates when version does not match")
    void testOptimisticLocking_RejectsStaleUpdate() {
        LocalDateTime now = LocalDateTime.now();
        BannerDto created = bannerService.createBanner(CreateBannerRequest.builder()
                .title("Initial Title")
                .category(BannerCategory.BIRTHDAY)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build(), "admin@company.com");

        assertEquals(0L, created.getVersion());

        // Update 1: using version 0 succeeds and increments version
        UpdateBannerRequest update1 = UpdateBannerRequest.builder()
                .title("Updated Title By Admin 1")
                .category(BannerCategory.BIRTHDAY)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .version(0L)
                .build();

        BannerDto updated = bannerService.updateBanner(created.getId(), update1, "admin1@company.com");
        assertNotEquals(0L, updated.getVersion());

        // Update 2: trying to update using stale version 0 throws ObjectOptimisticLockingFailureException
        UpdateBannerRequest staleUpdate = UpdateBannerRequest.builder()
                .title("Stale Update By Admin 2")
                .category(BannerCategory.BIRTHDAY)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .version(0L) // Stale version!
                .build();

        assertThrows(ObjectOptimisticLockingFailureException.class, () ->
                bannerService.updateBanner(created.getId(), staleUpdate, "admin2@company.com")
        );
    }

    @Test
    @DisplayName("Soft-delete and toggle immediately evict cache and update feed")
    void testSoftDeleteAndToggle() {
        LocalDateTime now = LocalDateTime.now();
        BannerDto created = bannerService.createBanner(CreateBannerRequest.builder()
                .title("Toggle Test Banner")
                .category(BannerCategory.CELEBRATION)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(1))
                .build(), "admin@company.com");

        assertEquals(1, bannerService.getActiveBanners(null).size());

        // Soft delete/deactivate
        bannerService.deleteBanner(created.getId(), "admin@company.com");
        assertEquals(0, bannerService.getActiveBanners(null).size());

        // Toggle back active
        BannerDto toggled = bannerService.toggleBannerStatus(created.getId(), "admin@company.com");
        assertTrue(toggled.getIsActive());
        assertEquals(1, bannerService.getActiveBanners(null).size());
    }

    @Test
    @DisplayName("Title containing only HTML tags or script blocks throws IllegalArgumentException instead of DB 500")
    void testCreateBanner_WithOnlyHtmlTagsInTitle_ThrowsIllegalArgumentException() {
        LocalDateTime now = LocalDateTime.now();
        CreateBannerRequest scriptOnly = CreateBannerRequest.builder()
                .title("<script>evil()</script>")
                .category(BannerCategory.ANNOUNCEMENT)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(1))
                .build();

        IllegalArgumentException ex1 = assertThrows(IllegalArgumentException.class, () ->
                bannerService.createBanner(scriptOnly, "admin@company.com")
        );
        assertTrue(ex1.getMessage().contains("Banner title cannot be empty or contain only HTML tags"));

        CreateBannerRequest emptyTags = CreateBannerRequest.builder()
                .title("<h1>   </h1>")
                .category(BannerCategory.ANNOUNCEMENT)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(1))
                .build();

        IllegalArgumentException ex2 = assertThrows(IllegalArgumentException.class, () ->
                bannerService.createBanner(emptyTags, "admin@company.com")
        );
        assertTrue(ex2.getMessage().contains("Banner title cannot be empty or contain only HTML tags"));
    }

    @Test
    @DisplayName("Toggling an inactive banner to active when 15 active banners exist is rejected")
    void testToggleInactiveBanner_When15ActiveBannersExist_ThrowsIllegalStateException() {
        LocalDateTime now = LocalDateTime.now();
        for (int i = 1; i <= 15; i++) {
            bannerService.createBanner(CreateBannerRequest.builder()
                    .title("Active Banner " + i)
                    .category(BannerCategory.ANNOUNCEMENT)
                    .startDate(now.minusHours(1))
                    .expiryDate(now.plusDays(2))
                    .isActive(true)
                    .build(), "admin@company.com");
        }

        BannerDto inactiveBanner = bannerService.createBanner(CreateBannerRequest.builder()
                .title("Inactive Banner 16")
                .category(BannerCategory.ANNOUNCEMENT)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .isActive(false)
                .build(), "admin@company.com");

        assertThrows(IllegalStateException.class, () ->
                bannerService.toggleBannerStatus(inactiveBanner.getId(), "admin@company.com")
        );

        // Also test updateBanner attempting to activate the 16th banner
        UpdateBannerRequest activateReq = UpdateBannerRequest.builder()
                .title("Attempt to Activate Banner 16")
                .category(BannerCategory.ANNOUNCEMENT)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .isActive(true)
                .build();

        assertThrows(IllegalStateException.class, () ->
                bannerService.updateBanner(inactiveBanner.getId(), activateReq, "admin@company.com")
        );
    }

    @Test
    @DisplayName("Updating an already active banner when 15 active banners exist succeeds without false positive block")
    void testUpdateAlreadyActiveBanner_When15ActiveBannersExist_Succeeds() {
        LocalDateTime now = LocalDateTime.now();
        BannerDto firstBanner = null;
        for (int i = 1; i <= 15; i++) {
            BannerDto created = bannerService.createBanner(CreateBannerRequest.builder()
                    .title("Active Banner " + i)
                    .category(BannerCategory.ANNOUNCEMENT)
                    .startDate(now.minusHours(1))
                    .expiryDate(now.plusDays(2))
                    .isActive(true)
                    .build(), "admin@company.com");
            if (i == 1) {
                firstBanner = created;
            }
        }
        assertNotNull(firstBanner);
        final BannerDto targetBanner = firstBanner;

        UpdateBannerRequest updateReq = UpdateBannerRequest.builder()
                .title("Updated Title for Banner 1")
                .category(BannerCategory.ANNOUNCEMENT)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .isActive(true)
                .version(targetBanner.getVersion())
                .build();

        BannerDto updated = assertDoesNotThrow(() ->
                bannerService.updateBanner(targetBanner.getId(), updateReq, "admin@company.com")
        );
        assertEquals("Updated Title for Banner 1", updated.getTitle());
    }

    @Test
    @DisplayName("Sanitizer handles nested, unclosed, or malformed script tags cleanly")
    void testSanitizeText_NestedUnclosedOrMalformedScriptTag() {
        LocalDateTime now = LocalDateTime.now();

        // Nested script attack: <scr<script>ipt>alert(1)</script>Hello -> strips script, retains "Hello"
        CreateBannerRequest nestedScriptReq = CreateBannerRequest.builder()
                .title("<scr<script>ipt>alert(1)</script>Hello")
                .category(BannerCategory.ANNOUNCEMENT)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build();

        BannerDto nestedResult = bannerService.createBanner(nestedScriptReq, "admin@company.com");
        assertEquals("Hello", nestedResult.getTitle());

        // Unclosed script attack: <script src='http://evil.com/x.js'> -> becomes empty -> rejected
        CreateBannerRequest unclosedScriptReq = CreateBannerRequest.builder()
                .title("<script src='http://evil.com/x.js'>")
                .category(BannerCategory.ANNOUNCEMENT)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build();

        assertThrows(IllegalArgumentException.class, () ->
                bannerService.createBanner(unclosedScriptReq, "admin@company.com")
        );
    }

    @Test
    @DisplayName("Toggling reaction idempotently adds and removes emoji reactions with authoritative state sync")
    void testToggleReaction_IdempotentOneTapAndServerReconcile() {
        LocalDateTime now = LocalDateTime.now();
        BannerDto banner = bannerService.createBanner(CreateBannerRequest.builder()
                .title("Town Hall Announcement")
                .bannerType(com.example.hr_management_backend.features.banners.model.BannerType.NEWS)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build(), "admin@company.com");

        var emp999 = employeeRepository.save(com.example.hr_management_backend.features.employees.model.Employee.builder()
                .firstName("React")
                .lastName("Tester")
                .email("react999." + java.util.UUID.randomUUID() + "@company.com")
                .role("EMPLOYEE")
                .status("ACTIVE")
                .build());
        Long empId = emp999.getId();

        // 1. First tap: Add LIKE
        var summary1 = bannerService.toggleReaction(banner.getId(), com.example.hr_management_backend.features.banners.model.BannerReactionType.LIKE, empId);
        assertEquals(1L, summary1.getReactionCounts().get("LIKE"));
        assertEquals(1L, summary1.getTotalReactions());
        assertTrue(summary1.getUserReactions().contains("LIKE"));

        // 2. Second tap: Remove LIKE
        var summary2 = bannerService.toggleReaction(banner.getId(), com.example.hr_management_backend.features.banners.model.BannerReactionType.LIKE, empId);
        assertEquals(0L, summary2.getReactionCounts().get("LIKE"));
        assertEquals(0L, summary2.getTotalReactions());
        assertFalse(summary2.getUserReactions().contains("LIKE"));

        // 3. Add multiple different reactions: LOVE and CELEBRATE
        bannerService.toggleReaction(banner.getId(), com.example.hr_management_backend.features.banners.model.BannerReactionType.LOVE, empId);
        var summary3 = bannerService.toggleReaction(banner.getId(), com.example.hr_management_backend.features.banners.model.BannerReactionType.CELEBRATE, empId);
        assertEquals(1L, summary3.getReactionCounts().get("LOVE"));
        assertEquals(1L, summary3.getReactionCounts().get("CELEBRATE"));
        assertEquals(2L, summary3.getTotalReactions());
        assertTrue(summary3.getUserReactions().contains("LOVE"));
        assertTrue(summary3.getUserReactions().contains("CELEBRATE"));
    }

    @Test
    @DisplayName("2-Query batch pipeline hydrates counts and user-specific reactions without 2N+1 queries")
    void testBatchReactionHydration_TwoQueryPipeline() {
        LocalDateTime now = LocalDateTime.now();
        BannerDto b1 = bannerService.createBanner(CreateBannerRequest.builder()
                .title("Post 1")
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build(), "admin@company.com");

        BannerDto b2 = bannerService.createBanner(CreateBannerRequest.builder()
                .title("Post 2")
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build(), "admin@company.com");

        var e1 = employeeRepository.save(com.example.hr_management_backend.features.employees.model.Employee.builder()
                .firstName("Batch")
                .lastName("One")
                .email("batch1." + java.util.UUID.randomUUID() + "@company.com")
                .role("EMPLOYEE")
                .status("ACTIVE")
                .build());
        var e2 = employeeRepository.save(com.example.hr_management_backend.features.employees.model.Employee.builder()
                .firstName("Batch")
                .lastName("Two")
                .email("batch2." + java.util.UUID.randomUUID() + "@company.com")
                .role("EMPLOYEE")
                .status("ACTIVE")
                .build());
        Long emp1 = e1.getId();
        Long emp2 = e2.getId();

        // emp1 likes b1 and b2
        bannerService.toggleReaction(b1.getId(), com.example.hr_management_backend.features.banners.model.BannerReactionType.LIKE, emp1);
        bannerService.toggleReaction(b2.getId(), com.example.hr_management_backend.features.banners.model.BannerReactionType.LIKE, emp1);

        // emp2 celebrates b1
        bannerService.toggleReaction(b1.getId(), com.example.hr_management_backend.features.banners.model.BannerReactionType.CELEBRATE, emp2);

        // Fetch feed as emp1
        List<BannerDto> feedForEmp1 = bannerService.getActiveBanners(null, emp1);
        assertEquals(2, feedForEmp1.size());

        BannerDto resB1 = feedForEmp1.stream().filter(b -> b.getId().equals(b1.getId())).findFirst().orElseThrow();
        assertEquals(1L, resB1.getReactionCounts().get("LIKE"));
        assertEquals(1L, resB1.getReactionCounts().get("CELEBRATE"));
        assertEquals(2L, resB1.getTotalReactions());
        assertTrue(resB1.getUserReactions().contains("LIKE"));
        assertFalse(resB1.getUserReactions().contains("CELEBRATE")); // CELEBRATE was by emp2!

        BannerDto resB2 = feedForEmp1.stream().filter(b -> b.getId().equals(b2.getId())).findFirst().orElseThrow();
        assertEquals(1L, resB2.getReactionCounts().get("LIKE"));
        assertTrue(resB2.getUserReactions().contains("LIKE"));
    }

    @Test
    @DisplayName("Engage feed filters cleanly between News and Celebrations")
    void testEngageFeed_FilteredByBannerTypeAndCelebrationSubtype() {
        LocalDateTime now = LocalDateTime.now();

        // 1. News post
        bannerService.createBanner(CreateBannerRequest.builder()
                .title("Quarterly Town Hall")
                .bannerType(com.example.hr_management_backend.features.banners.model.BannerType.NEWS)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build(), "admin@company.com");

        // 2. Birthday celebration
        bannerService.createBanner(CreateBannerRequest.builder()
                .title("Happy Birthday Alex")
                .bannerType(com.example.hr_management_backend.features.banners.model.BannerType.CELEBRATION)
                .celebrationType(com.example.hr_management_backend.features.banners.model.CelebrationType.BIRTHDAY)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build(), "admin@company.com");

        // 3. Anniversary celebration
        bannerService.createBanner(CreateBannerRequest.builder()
                .title("Happy 5th Anniversary Sam")
                .bannerType(com.example.hr_management_backend.features.banners.model.BannerType.CELEBRATION)
                .celebrationType(com.example.hr_management_backend.features.banners.model.CelebrationType.ANNIVERSARY)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build(), "admin@company.com");

        // Feed: News Tab
        List<BannerDto> newsFeed = bannerService.getEngageFeed(com.example.hr_management_backend.features.banners.model.BannerType.NEWS, null, 1L);
        assertEquals(1, newsFeed.size());
        assertEquals("Quarterly Town Hall", newsFeed.get(0).getTitle());

        // Feed: Celebrations Tab - All
        List<BannerDto> celebFeedAll = bannerService.getEngageFeed(com.example.hr_management_backend.features.banners.model.BannerType.CELEBRATION, null, 1L);
        assertEquals(2, celebFeedAll.size());

        // Feed: Celebrations Tab - Birthday Filter
        List<BannerDto> birthdayFeed = bannerService.getEngageFeed(com.example.hr_management_backend.features.banners.model.BannerType.CELEBRATION, com.example.hr_management_backend.features.banners.model.CelebrationType.BIRTHDAY, 1L);
        assertEquals(1, birthdayFeed.size());
        assertEquals("Happy Birthday Alex", birthdayFeed.get(0).getTitle());
    }

    @Test
    @DisplayName("Pre-scheduled future banners (startDate > now) do not consume the live concurrency limit of 15")
    void testLiveConcurrencyCap_FutureBannersDoNotBlockImmediateNews() {
        LocalDateTime now = LocalDateTime.now();

        // Schedule 15 banners in the future (next week)
        for (int i = 1; i <= 15; i++) {
            bannerService.createBanner(CreateBannerRequest.builder()
                    .title("Future Scheduled Banner " + i)
                    .startDate(now.plusDays(7))
                    .expiryDate(now.plusDays(10))
                    .isActive(true)
                    .build(), "admin@company.com");
        }

        // Now create a currently live active banner -> MUST SUCCEED without hitting 15 cap!
        assertDoesNotThrow(() ->
                bannerService.createBanner(CreateBannerRequest.builder()
                        .title("Immediate Active Breaking News")
                        .startDate(now.minusHours(1))
                        .expiryDate(now.plusDays(1))
                        .isActive(true)
                        .build(), "admin@company.com")
        );
    }

    @Test
    @DisplayName("BannerLifecycleService generates birthday/anniversary banners and avoids duplicates")
    void testBannerLifecycleService_MilestoneGenerationAndDuplicateGuards() {
        java.time.LocalDate today = java.time.LocalDate.now();

        // Create birthday employee
        var empBday = employeeRepository.save(com.example.hr_management_backend.features.employees.model.Employee.builder()
                .firstName("Alice")
                .lastName("Smith")
                .email("alice.test@company.internal")
                .role("EMPLOYEE")
                .status("ACTIVE")
                .dateOfBirth(today.minusYears(28))
                .joiningDate(today.minusYears(3))
                .build());

        // Create same-day new hire (0 years completed)
        var empNewHire = employeeRepository.save(com.example.hr_management_backend.features.employees.model.Employee.builder()
                .firstName("Bob")
                .lastName("Newbie")
                .email("bob.newbie@company.internal")
                .role("EMPLOYEE")
                .status("ACTIVE")
                .dateOfBirth(today.minusYears(22).plusMonths(2)) // DOB not today
                .joiningDate(today) // Joining TODAY -> 0 years!
                .build());

        // Generate milestones
        bannerLifecycleService.generateMilestonesForDate(today);

        // Verify Alice received birthday banner and anniversary banner
        List<BannerDto> activeBanners = bannerService.getActiveBanners(null, null);
        assertTrue(activeBanners.stream().anyMatch(b -> b.getTitle().contains("Happy Birthday, Alice!")));
        assertTrue(activeBanners.stream().anyMatch(b -> b.getTitle().contains("Work Anniversary, Alice!")));

        // Verify Bob (0-year hire) DID NOT receive a 0th anniversary banner
        assertFalse(activeBanners.stream().anyMatch(b -> b.getTitle().contains("Bob")));

        // Run lifecycle again -> duplicate guard should prevent duplicates
        int countBefore = bannerRepository.findAll().size();
        bannerLifecycleService.generateMilestonesForDate(today);
        int countAfter = bannerRepository.findAll().size();
        assertEquals(countBefore, countAfter);
    }

    @Test
    @DisplayName("Relative internal image URLs from upload endpoint are accepted while protocol-relative URLs are rejected")
    void testCreateBanner_SupportsRelativeInternalImageUrlsAndRejectsProtocolRelativeBypass() {
        LocalDateTime now = LocalDateTime.now();
        CreateBannerRequest validRelativeReq = CreateBannerRequest.builder()
                .title("Internal Image Announcement")
                .imageUrl("/api/v1/banners/images/1234-uuid_company_news.png")
                .actionUrl("/engage?tab=news")
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build();

        BannerDto created = bannerService.createBanner(validRelativeReq, "admin@company.com");
        assertEquals("/api/v1/banners/images/1234-uuid_company_news.png", created.getImageUrl());
        assertEquals("/engage?tab=news", created.getActionUrl());

        CreateBannerRequest protocolRelativeReq = CreateBannerRequest.builder()
                .title("Protocol Relative Exploit")
                .imageUrl("//evil.com/phishing.png")
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build();

        assertThrows(IllegalArgumentException.class, () ->
                bannerService.createBanner(protocolRelativeReq, "admin@company.com")
        );
    }

    @Test
    @DisplayName("Reaction mutations with explicit action (ADD / REMOVE) are strictly idempotent")
    void testToggleReaction_IdempotentAddAndRemove() {
        LocalDateTime now = LocalDateTime.now();
        CreateBannerRequest request = CreateBannerRequest.builder()
                .title("Social Post for Idempotency")
                .startDate(now.minusHours(1))
                .expiryDate(now.plusDays(2))
                .build();

        BannerDto banner = bannerService.createBanner(request, "admin@company.com");

        var idemEmp = employeeRepository.save(com.example.hr_management_backend.features.employees.model.Employee.builder()
                .firstName("Idem")
                .lastName("Tester")
                .email("idem." + java.util.UUID.randomUUID() + "@company.com")
                .role("EMPLOYEE")
                .status("ACTIVE")
                .build());

        // Action ADD invoked twice
        var summary1 = bannerService.toggleReaction(banner.getId(), com.example.hr_management_backend.features.banners.model.BannerReactionType.LIKE, idemEmp.getId(), "ADD");
        assertEquals(1L, summary1.getReactionCounts().get("LIKE"));
        assertTrue(summary1.getUserReactions().contains("LIKE"));

        var summary2 = bannerService.toggleReaction(banner.getId(), com.example.hr_management_backend.features.banners.model.BannerReactionType.LIKE, idemEmp.getId(), "ADD");
        assertEquals(1L, summary2.getReactionCounts().get("LIKE"));
        assertTrue(summary2.getUserReactions().contains("LIKE"));

        // Action REMOVE invoked twice
        var summary3 = bannerService.toggleReaction(banner.getId(), com.example.hr_management_backend.features.banners.model.BannerReactionType.LIKE, idemEmp.getId(), "REMOVE");
        assertEquals(0L, summary3.getReactionCounts().get("LIKE"));
        assertFalse(summary3.getUserReactions().contains("LIKE"));

        var summary4 = bannerService.toggleReaction(banner.getId(), com.example.hr_management_backend.features.banners.model.BannerReactionType.LIKE, idemEmp.getId(), "REMOVE");
        assertEquals(0L, summary4.getReactionCounts().get("LIKE"));
        assertFalse(summary4.getUserReactions().contains("LIKE"));
    }

    @Test
    @DisplayName("Lifecycle service batch purges expired celebration banners and associated reactions")
    void testBannerLifecycleService_BatchPurgesExpiredCelebrations() {
        LocalDateTime now = LocalDateTime.now();
        java.time.LocalDate today = java.time.LocalDate.now();

        // Expired celebration banner
        var expiredCeleb = bannerRepository.save(com.example.hr_management_backend.features.banners.model.Banner.builder()
                .title("Expired Birthday")
                .bannerType(com.example.hr_management_backend.features.banners.model.BannerType.CELEBRATION)
                .celebrationType(com.example.hr_management_backend.features.banners.model.CelebrationType.BIRTHDAY)
                .category(BannerCategory.BIRTHDAY)
                .startDate(now.minusDays(5))
                .expiryDate(now.minusDays(2))
                .isActive(true)
                .build());

        bannerReactionRepository.save(com.example.hr_management_backend.features.banners.model.BannerReaction.builder()
                .bannerId(expiredCeleb.getId())
                .employeeId(202L)
                .reactionType(com.example.hr_management_backend.features.banners.model.BannerReactionType.WISH)
                .createdAt(now.minusDays(3))
                .build());

        // Live celebration banner (should not be purged)
        var liveCeleb = bannerRepository.save(com.example.hr_management_backend.features.banners.model.Banner.builder()
                .title("Live Birthday")
                .bannerType(com.example.hr_management_backend.features.banners.model.BannerType.CELEBRATION)
                .celebrationType(com.example.hr_management_backend.features.banners.model.CelebrationType.BIRTHDAY)
                .category(BannerCategory.BIRTHDAY)
                .startDate(now.minusHours(1))
                .expiryDate(now.plusHours(12))
                .isActive(true)
                .build());

        // Purge expired celebrations
        bannerLifecycleService.purgeExpiredCelebrations(today);

        assertFalse(bannerRepository.existsById(expiredCeleb.getId()));
        assertTrue(bannerRepository.existsById(liveCeleb.getId()));
    }

    @Test
    @DisplayName("Scheduled future banner enqueues custom push notification into outbox table")
    void testCreateBanner_ScheduledFuturePostEnqueuedToOutboxWithCustomNotification() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime tomorrow = now.plusDays(1);

        CreateBannerRequest request = CreateBannerRequest.builder()
                .title("Future Hackathon Announcement")
                .subtitle("Starting tomorrow in main auditorium")
                .bannerType(com.example.hr_management_backend.features.banners.model.BannerType.NEWS)
                .category(BannerCategory.ANNOUNCEMENT)
                .startDate(tomorrow)
                .expiryDate(tomorrow.plusDays(2))
                .sendPushNotification(true)
                .customNotificationTitle("🚀 Tomorrow: Annual Hackathon!")
                .customNotificationBody("Doors open at 9 AM. Bring your laptops!")
                .isActive(true)
                .build();

        BannerDto created = bannerService.createBanner(request, "admin@company.com");
        assertNotNull(created.getId());

        var outboxList = outboxNotificationRepository.findByBannerId(created.getId());
        assertEquals(1, outboxList.size());

        var outbox = outboxList.get(0);
        assertEquals(com.example.hr_management_backend.features.notifications.model.OutboxStatus.PENDING, outbox.getStatus());
        assertEquals("🚀 Tomorrow: Annual Hackathon!", outbox.getTitle());
        assertEquals("Doors open at 9 AM. Bring your laptops!", outbox.getBody());
        assertEquals(tomorrow.truncatedTo(java.time.temporal.ChronoUnit.SECONDS),
                outbox.getScheduledAt().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
    }

    @Test
    @DisplayName("Deleting or deactivating a banner cancels pending outbox notifications")
    void testDeleteBanner_CancelsPendingOutboxNotifications() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime nextWeek = now.plusDays(7);

        CreateBannerRequest request = CreateBannerRequest.builder()
                .title("Next Week Gala")
                .bannerType(com.example.hr_management_backend.features.banners.model.BannerType.NEWS)
                .category(BannerCategory.OFFICE_EVENT)
                .startDate(nextWeek)
                .expiryDate(nextWeek.plusDays(1))
                .sendPushNotification(true)
                .isActive(true)
                .build();

        BannerDto created = bannerService.createBanner(request, "admin@company.com");
        var outboxBefore = outboxNotificationRepository.findByBannerId(created.getId());
        assertEquals(com.example.hr_management_backend.features.notifications.model.OutboxStatus.PENDING, outboxBefore.get(0).getStatus());

        bannerService.deleteBanner(created.getId(), "admin@company.com");

        var outboxAfter = outboxNotificationRepository.findByBannerId(created.getId());
        assertEquals(com.example.hr_management_backend.features.notifications.model.OutboxStatus.FAILED, outboxAfter.get(0).getStatus());
        assertTrue(outboxAfter.get(0).getErrorMessage().contains("Cancelled"));
    }

    @Test
    @DisplayName("Milestone employee detection calculates tenure and auto-generates prefill templates")
    void testGetMilestoneEmployees_CalculatesUpcomingBirthdaysAndAnniversaries() {
        java.time.LocalDate today = java.time.LocalDate.now();
        java.time.LocalDate tomorrow = today.plusDays(1);

        var emp = employeeRepository.save(com.example.hr_management_backend.features.employees.model.Employee.builder()
                .firstName("TestAnniv")
                .lastName("Specialist")
                .email("anniv.test@company.com")
                .department("Product")
                .designation("Senior Analyst")
                .status("ACTIVE")
                .dateOfBirth(today.minusYears(28).plusDays(5)) // Birthday in 5 days
                .joiningDate(tomorrow.minusYears(3)) // 3rd Work Anniversary tomorrow
                .build());

        var milestones = bannerService.getMilestoneEmployees();
        assertFalse(milestones.isEmpty());

        var match = milestones.stream().filter(m -> m.getId().equals(emp.getId())).findFirst();
        assertTrue(match.isPresent());

        var m = match.get();
        assertEquals(3, m.getAnniversaryYears());
        assertEquals(1, m.getUpcomingAnniversaryDays());
        assertTrue(m.getMilestoneLabel().contains("3rd Work Anniversary (Tomorrow)"));
        assertTrue(m.getSuggestedTitle().contains("3rd"));
        assertTrue(m.getSuggestedNotificationTitle().contains("Tomorrow marks TestAnniv Specialist's 3rd Anniversary!"));

        // Clean up
        employeeRepository.delete(emp);
    }

    @Test
    @DisplayName("Leap-year birth date (Feb 29) and joining date (Feb 29) do not throw DateTimeException in non-leap years")
    void testGetMilestoneEmployees_LeapYearDobAndJoiningDate_DoesNotThrowDateTimeException() {
        var leapEmp = employeeRepository.save(com.example.hr_management_backend.features.employees.model.Employee.builder()
                .firstName("LeapYear")
                .lastName("Hero")
                .email("leap.hero@company.com")
                .department("Engineering")
                .designation("Platform Engineer")
                .status("ACTIVE")
                .dateOfBirth(java.time.LocalDate.of(2000, 2, 29)) // Born on leap day
                .joiningDate(java.time.LocalDate.of(2024, 2, 29)) // Joined on leap day
                .build());

        // Execution must complete gracefully without java.time.DateTimeException
        assertDoesNotThrow(() -> {
            var milestones = bannerService.getMilestoneEmployees();
            assertNotNull(milestones);
        });

        // Clean up
        employeeRepository.delete(leapEmp);
    }

    @Test
    @DisplayName("Atomic outbox transition prevents duplicate claims across concurrent instances")
    void testOutboxNotification_MultiInstanceAtomicTransition_PreventsDuplicateClaims() {
        var notification = outboxNotificationRepository.save(
                com.example.hr_management_backend.features.notifications.model.OutboxNotification.builder()
                        .bannerId(999L)
                        .title("Scheduled Event")
                        .body("Event Body")
                        .status(com.example.hr_management_backend.features.notifications.model.OutboxStatus.PENDING)
                        .scheduledAt(LocalDateTime.now().minusMinutes(1))
                        .createdAt(LocalDateTime.now().minusMinutes(2))
                        .retryCount(0)
                        .build()
        );

        // Instance 1 claims the pending notification: succeeds (returns 1)
        int claimedByInstance1 = outboxNotificationRepository.transitionStatus(
                notification.getId(),
                com.example.hr_management_backend.features.notifications.model.OutboxStatus.PROCESSING,
                com.example.hr_management_backend.features.notifications.model.OutboxStatus.PENDING
        );
        assertEquals(1, claimedByInstance1);

        // Instance 2 attempts to claim the same notification concurrently: fails (returns 0)
        int claimedByInstance2 = outboxNotificationRepository.transitionStatus(
                notification.getId(),
                com.example.hr_management_backend.features.notifications.model.OutboxStatus.PROCESSING,
                com.example.hr_management_backend.features.notifications.model.OutboxStatus.PENDING
        );
        assertEquals(0, claimedByInstance2);

        // Clean up
        outboxNotificationRepository.delete(notification);
    }

    @Test
    @DisplayName("Regression: Overlapping future banner cap enforces 15 max and manual celebration banners survive midnight purge")
    void testOverlappingFutureWindowCapAndManualCelebrationPreserved() {
        LocalDateTime futureStart = LocalDateTime.now().plusDays(14);
        LocalDateTime futureEnd = futureStart.plusDays(2);

        for (int i = 1; i <= 15; i++) {
            bannerService.createBanner(CreateBannerRequest.builder()
                    .title("Future Window Banner " + i)
                    .startDate(futureStart)
                    .expiryDate(futureEnd)
                    .isActive(true)
                    .build(), "admin@company.com");
        }

        // 16th overlapping future banner in same window MUST be rejected
        assertThrows(IllegalStateException.class, () ->
                bannerService.createBanner(CreateBannerRequest.builder()
                        .title("Future Window Overflow 16")
                        .startDate(futureStart.plusHours(1))
                        .expiryDate(futureEnd.minusHours(1))
                        .isActive(true)
                        .build(), "admin@company.com"));

        // Manual HR celebration banner that has expired must NOT be wiped by system milestone purge
        var manualExpired = bannerRepository.save(com.example.hr_management_backend.features.banners.model.Banner.builder()
                .title("Manual Founder Appreciation")
                .bannerType(com.example.hr_management_backend.features.banners.model.BannerType.CELEBRATION)
                .celebrationType(com.example.hr_management_backend.features.banners.model.CelebrationType.ANNIVERSARY)
                .category(BannerCategory.BIRTHDAY)
                .startDate(LocalDateTime.now().minusDays(4))
                .expiryDate(LocalDateTime.now().minusDays(1))
                .createdById(1L)
                .createdByEmail("hr@company.com")
                .isActive(true)
                .build());

        bannerLifecycleService.purgeExpiredCelebrations(java.time.LocalDate.now());
        assertTrue(bannerRepository.existsById(manualExpired.getId()));
    }
}


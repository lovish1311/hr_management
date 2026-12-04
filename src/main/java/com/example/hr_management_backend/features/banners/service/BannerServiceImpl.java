package com.example.hr_management_backend.features.banners.service;

import com.example.hr_management_backend.core.exception.ResourceNotFoundException;
import com.example.hr_management_backend.features.banners.dto.BannerDto;
import com.example.hr_management_backend.features.banners.dto.BannerReactionSummaryDto;
import com.example.hr_management_backend.features.banners.dto.*;
import com.example.hr_management_backend.features.banners.model.*;
import com.example.hr_management_backend.features.banners.repository.BannerReactionCountProjection;
import com.example.hr_management_backend.features.banners.repository.BannerReactionRepository;
import com.example.hr_management_backend.features.banners.repository.BannerRepository;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import com.example.hr_management_backend.features.notifications.service.OutboxNotificationService;
import com.example.hr_management_backend.features.notifications.service.PushNotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.annotation.Lazy;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
@Slf4j
public class BannerServiceImpl implements BannerService {

    private static final int MAX_ACTIVE_BANNERS_LIMIT = 15;
    private static final Pattern SCRIPT_BLOCK_PATTERN = Pattern.compile("<(script|style)[^>]*>.*?(</(script|style)>|$)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern NESTED_SCRIPT_PATTERN = Pattern.compile("<\\s*sc?r?i?p?t?<\\s*/?\\s*script[^>]*>[a-z]*>?", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCRIPT_TAG_PATTERN = Pattern.compile("<\\s*/?\\s*(script|style)[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern DANGLING_SCRIPT_PATTERN = Pattern.compile("<\\s*(script|style).*$", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]*>");
    private static final Pattern VALID_URL_PATTERN = Pattern.compile("^((https?://[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=]+)|(/[a-zA-Z0-9_\\-][a-zA-Z0-9_\\-./?#&=%]*))?$", Pattern.CASE_INSENSITIVE);

    private final BannerRepository bannerRepository;
    private final BannerReactionRepository bannerReactionRepository;
    private final EmployeeRepository employeeRepository;
    private final PushNotificationService pushNotificationService;
    private final OutboxNotificationService outboxNotificationService;

    @Lazy
    @Autowired
    private BannerServiceImpl self;

    /**
     * Cache active candidate pool (where expiryDate >= NOW).
     * Returns detached unmodifiable snapshot instances to prevent concurrent thread mutation of cached entities.
     * Intra-class invocation via @Lazy self ensures Spring AOP Caffeine caching proxy intercept.
     */
    @Cacheable(value = "banner_candidates", key = "'all'")
    public List<Banner> getCandidateBanners() {
        List<Banner> candidates = bannerRepository.findActiveCandidates(LocalDateTime.now());
        return List.copyOf(candidates.stream()
                .map(this::cloneBannerSnapshot)
                .toList());
    }

    private Banner cloneBannerSnapshot(Banner b) {
        return Banner.builder()
                .id(b.getId())
                .title(b.getTitle())
                .subtitle(b.getSubtitle())
                .category(b.getCategory())
                .bannerType(b.getBannerType())
                .celebrationType(b.getCelebrationType())
                .targetEmployeeId(b.getTargetEmployeeId())
                .imageUrl(b.getImageUrl())
                .actionUrl(b.getActionUrl())
                .actionButtonText(b.getActionButtonText())
                .backgroundGradient(b.getBackgroundGradient())
                .targetDepartment(b.getTargetDepartment())
                .startDate(b.getStartDate())
                .expiryDate(b.getExpiryDate())
                .displayOrder(b.getDisplayOrder())
                .isActive(b.getIsActive())
                .createdById(b.getCreatedById())
                .createdByEmail(b.getCreatedByEmail())
                .createdAt(b.getCreatedAt())
                .updatedAt(b.getUpdatedAt())
                .version(b.getVersion())
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<BannerDto> getActiveBanners(String userDepartment, Long currentEmployeeId) {
        LocalDateTime now = LocalDateTime.now();
        List<Banner> candidates = self.getCandidateBanners();

        List<Banner> activeList = candidates.stream()
                .filter(b -> Boolean.TRUE.equals(b.getIsActive()))
                .filter(b -> !now.isBefore(b.getStartDate()) && !now.isAfter(b.getExpiryDate()))
                .filter(b -> matchesDepartment(b.getTargetDepartment(), userDepartment))
                .toList();

        return mapToDtoBatch(activeList, currentEmployeeId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<BannerDto> getEngageFeed(BannerType bannerType, CelebrationType celebrationType, String userDepartment, Long currentEmployeeId) {
        LocalDateTime now = LocalDateTime.now();
        List<Banner> candidates = self.getCandidateBanners();

        List<Banner> filtered = candidates.stream()
                .filter(b -> Boolean.TRUE.equals(b.getIsActive()))
                .filter(b -> !now.isBefore(b.getStartDate()) && !now.isAfter(b.getExpiryDate()))
                .filter(b -> matchesDepartment(b.getTargetDepartment(), userDepartment))
                .filter(b -> bannerType == null || b.getBannerType() == bannerType)
                .filter(b -> celebrationType == null || b.getCelebrationType() == celebrationType)
                .toList();

        return mapToDtoBatch(filtered, currentEmployeeId);
    }

    @Override
    @Transactional
    public BannerReactionSummaryDto toggleReaction(Long bannerId, BannerReactionType reactionType, Long employeeId) {
        return toggleReaction(bannerId, reactionType, employeeId, "TOGGLE");
    }

    @Override
    @Transactional
    public BannerReactionSummaryDto toggleReaction(Long bannerId, BannerReactionType reactionType, Long employeeId, String action) {
        if (bannerId == null || reactionType == null || employeeId == null) {
            throw new IllegalArgumentException("Banner ID, reaction type, and employee ID are required.");
        }

        // Verify banner exists and is accessible to this employee
        Banner banner = bannerRepository.findById(bannerId)
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found with id: " + bannerId));
        validateBannerAccessible(banner, employeeId);

        // Execute reaction mutation in an isolated transaction to absorb rapid double-tap collisions cleanly
        self.executeReactionMutation(bannerId, employeeId, reactionType, action);

        // Fetch authoritative reaction summary for this banner
        List<BannerReaction> reactions = bannerReactionRepository.findByBannerId(bannerId);

        Map<String, Long> reactionCounts = new LinkedHashMap<>();
        for (BannerReactionType type : BannerReactionType.values()) {
            reactionCounts.put(type.name(), 0L);
        }

        Set<String> userReactions = new LinkedHashSet<>();
        long totalReactions = 0L;

        for (BannerReaction r : reactions) {
            String typeName = r.getReactionType().name();
            reactionCounts.put(typeName, reactionCounts.getOrDefault(typeName, 0L) + 1);
            totalReactions++;
            if (employeeId.equals(r.getEmployeeId())) {
                userReactions.add(typeName);
            }
        }

        return BannerReactionSummaryDto.builder()
                .bannerId(bannerId)
                .reactionCounts(reactionCounts)
                .userReactions(userReactions)
                .totalReactions(totalReactions)
                .build();
    }

    /**
     * Executes the reaction mutation (ADD, REMOVE, or TOGGLE) in an isolated transaction.
     * Absorbs rapid double-tap collisions cleanly without poisoning the outer transaction.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void executeReactionMutation(Long bannerId, Long employeeId, BannerReactionType reactionType, String action) {
        String resolvedAction = (action != null && !action.isBlank()) ? action.trim().toUpperCase() : "TOGGLE";

        if ("REMOVE".equals(resolvedAction)) {
            bannerReactionRepository.deleteByBannerIdAndEmployeeIdAndReactionType(bannerId, employeeId, reactionType);
            log.info("Reaction REMOVED: bannerId={}, employeeId={}, type={}", bannerId, employeeId, reactionType);
            return;
        }

        if ("ADD".equals(resolvedAction)) {
            if (bannerReactionRepository.existsByBannerIdAndEmployeeIdAndReactionType(bannerId, employeeId, reactionType)) {
                log.info("Reaction ADD already exists (idempotent no-op): bannerId={}, employeeId={}, type={}", bannerId, employeeId, reactionType);
                return;
            }
            try {
                BannerReaction reaction = BannerReaction.builder()
                        .bannerId(bannerId)
                        .employeeId(employeeId)
                        .reactionType(reactionType)
                        .createdAt(LocalDateTime.now())
                        .build();
                bannerReactionRepository.saveAndFlush(reaction);
                log.info("Reaction ADDED: bannerId={}, employeeId={}, type={}", bannerId, employeeId, reactionType);
            } catch (org.springframework.dao.DataIntegrityViolationException ex) {
                log.warn("Concurrent duplicate reaction insertion absorbed cleanly: bannerId={}, employeeId={}, type={}", bannerId, employeeId, reactionType);
            }
            return;
        }

        // Default TOGGLE behavior:
        int deleted = bannerReactionRepository.deleteByBannerIdAndEmployeeIdAndReactionType(bannerId, employeeId, reactionType);
        if (deleted > 0) {
            log.info("Reaction toggled OFF: bannerId={}, employeeId={}, type={}", bannerId, employeeId, reactionType);
        } else {
            if (bannerReactionRepository.existsByBannerIdAndEmployeeIdAndReactionType(bannerId, employeeId, reactionType)) {
                log.info("Reaction already present upon toggle insert: bannerId={}, employeeId={}, type={}", bannerId, employeeId, reactionType);
                return;
            }
            try {
                BannerReaction reaction = BannerReaction.builder()
                        .bannerId(bannerId)
                        .employeeId(employeeId)
                        .reactionType(reactionType)
                        .createdAt(LocalDateTime.now())
                        .build();
                bannerReactionRepository.saveAndFlush(reaction);
                log.info("Reaction toggled ON: bannerId={}, employeeId={}, type={}", bannerId, employeeId, reactionType);
            } catch (org.springframework.dao.DataIntegrityViolationException ex) {
                log.warn("Concurrent duplicate reaction insertion absorbed cleanly: bannerId={}, employeeId={}, type={}", bannerId, employeeId, reactionType);
            }
        }
    }

    /**
     * Backward-compatible delegation for executeToggle.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void executeToggle(Long bannerId, Long employeeId, BannerReactionType reactionType) {
        executeReactionMutation(bannerId, employeeId, reactionType, "TOGGLE");
    }

    @Override
    @Transactional(readOnly = true)
    public List<BannerDto> getAllBannersForManagement() {
        List<Banner> banners = bannerRepository.findAllByOrderByCreatedAtDesc();
        return mapToDtoBatch(banners, null);
    }

    @Override
    @Transactional(readOnly = true)
    public BannerDto getBannerById(Long id) {
        Banner banner = bannerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found with id: " + id));
        List<BannerDto> dtos = mapToDtoBatch(List.of(banner), null);
        return dtos.get(0);
    }

    @Override
    @Transactional
    @CacheEvict(value = "banner_candidates", allEntries = true)
    public BannerDto createBanner(CreateBannerRequest request, String actorEmail) {
        validateDates(request.getStartDate(), request.getExpiryDate());

        String cleanTitle = sanitizeText(request.getTitle());
        if (cleanTitle == null || cleanTitle.isBlank()) {
            throw new IllegalArgumentException("Banner title cannot be empty or contain only HTML tags.");
        }

        LocalDateTime now = LocalDateTime.now();
        boolean willBeActive = (request.getIsActive() == null || Boolean.TRUE.equals(request.getIsActive()))
                && !request.getStartDate().isAfter(now)
                && !request.getExpiryDate().isBefore(now);
        if (willBeActive) {
            checkActiveBannerCap();
        }

        Long actorEmpId = null;
        if (actorEmail != null) {
            actorEmpId = employeeRepository.findByEmail(actorEmail.trim().toLowerCase())
                    .map(Employee::getId)
                    .orElse(null);
        }

        BannerType bType = request.getBannerType() != null ? request.getBannerType() : BannerType.NEWS;
        BannerCategory category = resolveCategory(request.getCategory(), bType, request.getCelebrationType());

        Banner banner = Banner.builder()
                .title(cleanTitle)
                .subtitle(sanitizeText(request.getSubtitle()))
                .category(category)
                .bannerType(bType)
                .celebrationType(request.getCelebrationType())
                .targetEmployeeId(request.getTargetEmployeeId())
                .imageUrl(sanitizeUrl(request.getImageUrl()))
                .actionUrl(sanitizeUrl(request.getActionUrl()))
                .actionButtonText(sanitizeText(request.getActionButtonText()))
                .backgroundGradient(sanitizeText(request.getBackgroundGradient()))
                .targetDepartment(cleanDepartment(request.getTargetDepartment()))
                .startDate(request.getStartDate())
                .expiryDate(request.getExpiryDate())
                .displayOrder(request.getDisplayOrder() != null ? request.getDisplayOrder() : 0)
                .isActive(request.getIsActive() != null ? request.getIsActive() : true)
                .createdById(actorEmpId)
                .createdByEmail(actorEmail)
                .version(0L)
                .build();

        Banner saved = bannerRepository.saveAndFlush(banner);
        log.info("Banner created successfully: id={}, title='{}', type={}, actor={}", saved.getId(), saved.getTitle(), saved.getBannerType(), actorEmail);

        // Dispatch or schedule push notification asynchronously without blocking response
        try {
            dispatchBannerPushNotification(saved, request.getSendPushNotification(), request.getCustomNotificationTitle(), request.getCustomNotificationBody());
        } catch (Exception e) {
            log.error("[BannerServiceImpl] Push notification dispatch error for bannerId={}: {}", saved.getId(), e.getMessage());
        }

        return mapToDtoBatch(List.of(saved), actorEmpId).get(0);
    }

    @Override
    @Transactional
    @CacheEvict(value = "banner_candidates", allEntries = true)
    public BannerDto updateBanner(Long id, UpdateBannerRequest request, String actorEmail) {
        validateDates(request.getStartDate(), request.getExpiryDate());

        String cleanTitle = sanitizeText(request.getTitle());
        if (cleanTitle == null || cleanTitle.isBlank()) {
            throw new IllegalArgumentException("Banner title cannot be empty or contain only HTML tags.");
        }

        Banner banner = bannerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found with id: " + id));

        if (request.getVersion() != null && !request.getVersion().equals(banner.getVersion())) {
            throw new ObjectOptimisticLockingFailureException(Banner.class, id);
        }

        LocalDateTime now = LocalDateTime.now();
        boolean wasActive = Boolean.TRUE.equals(banner.getIsActive())
                && !banner.getStartDate().isAfter(now)
                && !banner.getExpiryDate().isBefore(now);

        LocalDateTime effectiveStart = request.getStartDate();
        LocalDateTime effectiveExpiry = request.getExpiryDate();
        boolean newIsActive = request.getIsActive() != null ? Boolean.TRUE.equals(request.getIsActive()) : Boolean.TRUE.equals(banner.getIsActive());

        boolean willBeActive = newIsActive
                && !effectiveStart.isAfter(now)
                && !effectiveExpiry.isBefore(now);

        // Enforce active banner cap only when activating an inactive or scheduled/expired banner
        if (!wasActive && willBeActive) {
            checkActiveBannerCap();
        }

        LocalDateTime oldStartDate = banner.getStartDate();
        BannerType bType = request.getBannerType() != null ? request.getBannerType() : banner.getBannerType();
        CelebrationType cType = bType == BannerType.CELEBRATION
                ? (request.getCelebrationType() != null ? request.getCelebrationType() : banner.getCelebrationType())
                : null;
        BannerCategory category = resolveCategory(request.getCategory(), bType, cType);

        banner.setTitle(cleanTitle);
        banner.setSubtitle(sanitizeText(request.getSubtitle()));
        banner.setCategory(category);
        banner.setBannerType(bType);
        banner.setCelebrationType(cType);
        if (bType != BannerType.CELEBRATION) {
            banner.setTargetEmployeeId(null);
        } else if (request.getTargetEmployeeId() != null) {
            banner.setTargetEmployeeId(request.getTargetEmployeeId());
        }
        banner.setImageUrl(sanitizeUrl(request.getImageUrl()));
        banner.setActionUrl(sanitizeUrl(request.getActionUrl()));
        banner.setActionButtonText(sanitizeText(request.getActionButtonText()));
        banner.setBackgroundGradient(sanitizeText(request.getBackgroundGradient()));
        banner.setTargetDepartment(cleanDepartment(request.getTargetDepartment()));
        banner.setStartDate(request.getStartDate());
        banner.setExpiryDate(request.getExpiryDate());

        if (request.getDisplayOrder() != null) {
            banner.setDisplayOrder(request.getDisplayOrder());
        }
        if (request.getIsActive() != null) {
            banner.setIsActive(request.getIsActive());
        }

        Banner saved = bannerRepository.saveAndFlush(banner);
        log.info("Banner updated successfully: id={}, title='{}', actor={}, version={}", saved.getId(), saved.getTitle(), actorEmail, saved.getVersion());

        if (!Boolean.TRUE.equals(saved.getIsActive()) || !Objects.equals(oldStartDate, saved.getStartDate())) {
            outboxNotificationService.cancelPendingForBanner(saved.getId());
        }

        if (Boolean.TRUE.equals(request.getSendPushNotification())) {
            try {
                dispatchBannerPushNotification(saved, true, request.getCustomNotificationTitle(), request.getCustomNotificationBody());
            } catch (Exception e) {
                log.error("[BannerServiceImpl] Push notification update error for bannerId={}: {}", saved.getId(), e.getMessage());
            }
        }

        return mapToDtoBatch(List.of(saved), null).get(0);
    }

    @Override
    @Transactional
    @CacheEvict(value = "banner_candidates", allEntries = true)
    public void deleteBanner(Long id, String actorEmail) {
        Banner banner = bannerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found with id: " + id));

        // Soft deactivation to preserve audit and historical records
        banner.setIsActive(false);
        bannerRepository.save(banner);
        outboxNotificationService.cancelPendingForBanner(id);
        log.info("Banner soft-deactivated/deleted: id={}, actor={}", id, actorEmail);
    }

    @Override
    @Transactional
    @CacheEvict(value = "banner_candidates", allEntries = true)
    public BannerDto toggleBannerStatus(Long id, String actorEmail) {
        Banner banner = bannerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found with id: " + id));

        boolean newStatus = !Boolean.TRUE.equals(banner.getIsActive());
        LocalDateTime now = LocalDateTime.now();
        if (newStatus && (banner.getStartDate() == null || !banner.getStartDate().isAfter(now))
                      && (banner.getExpiryDate() == null || !banner.getExpiryDate().isBefore(now))) {
            checkActiveBannerCap();
        }

        banner.setIsActive(newStatus);
        Banner saved = bannerRepository.save(banner);
        if (!newStatus) {
            outboxNotificationService.cancelPendingForBanner(id);
        }
        log.info("Banner status toggled to {}: id={}, actor={}", newStatus, id, actorEmail);
        return mapToDtoBatch(List.of(saved), null).get(0);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> getDistinctDepartments() {
        return employeeRepository.findDistinctDepartments();
    }

    @Override
    @Transactional(readOnly = true)
    public List<MilestoneEmployeeDto> getMilestoneEmployees() {
        LocalDate today = LocalDate.now();
        List<Employee> activeEmps = employeeRepository.findActiveEmployeesForMilestones(today);
        List<MilestoneEmployeeDto> result = new ArrayList<>();

        for (Employee emp : activeEmps) {
            String fullName = emp.getFirstName() + (emp.getLastName() != null && !emp.getLastName().isBlank() ? " " + emp.getLastName().trim() : "");
            boolean isBdayUpcoming = false;
            boolean isAnnivUpcoming = false;
            int bdayDays = -1;
            int annivDays = -1;
            int annivYears = 0;

            // Birthday check: within current month or upcoming 14 days
            if (emp.getDateOfBirth() != null) {
                LocalDate bdayThisYear = safeWithYear(emp.getDateOfBirth(), today.getYear());
                if (bdayThisYear.isBefore(today) && safeWithYear(emp.getDateOfBirth(), today.getYear() + 1).isBefore(today.plusDays(15))) {
                    bdayThisYear = safeWithYear(emp.getDateOfBirth(), today.getYear() + 1);
                }
                long diff = java.time.temporal.ChronoUnit.DAYS.between(today, bdayThisYear);
                if (diff >= 0 && diff <= 14) {
                    isBdayUpcoming = true;
                    bdayDays = (int) diff;
                }
            }

            // Anniversary check: within current month or upcoming 14 days
            if (emp.getJoiningDate() != null) {
                LocalDate annivThisYear = safeWithYear(emp.getJoiningDate(), today.getYear());
                if (annivThisYear.isBefore(today) && safeWithYear(emp.getJoiningDate(), today.getYear() + 1).isBefore(today.plusDays(15))) {
                    annivThisYear = safeWithYear(emp.getJoiningDate(), today.getYear() + 1);
                }
                long diff = java.time.temporal.ChronoUnit.DAYS.between(today, annivThisYear);
                int years = annivThisYear.getYear() - emp.getJoiningDate().getYear();
                if (diff >= 0 && diff <= 14 && years >= 1) {
                    isAnnivUpcoming = true;
                    annivDays = (int) diff;
                    annivYears = years;
                }
            }

            if (isBdayUpcoming || isAnnivUpcoming) {
                String label;
                String suggestedTitle;
                String suggestedSub;
                String notifTitle;
                String notifBody;

                if (isBdayUpcoming && (!isAnnivUpcoming || bdayDays <= annivDays)) {
                    String timeLabel = bdayDays == 0 ? "Today" : (bdayDays == 1 ? "Tomorrow" : "in " + bdayDays + " days");
                    label = fullName + " - Birthday (" + timeLabel + ")";
                    suggestedTitle = "🎂 Happy Birthday, " + emp.getFirstName() + "!";
                    suggestedSub = "Wishing " + emp.getFirstName() + " an extraordinary year filled with success and happiness!";
                    notifTitle = "🎂 " + (bdayDays == 0 ? "Today is " : "Tomorrow is ") + fullName + "'s Birthday!";
                    notifBody = "Drop your warmest wishes and celebrate together in Engage Hub! 🥳";
                } else {
                    String yearSuffix = getOrdinalSuffix(annivYears);
                    String timeLabel = annivDays == 0 ? "Today" : (annivDays == 1 ? "Tomorrow" : "in " + annivDays + " days");
                    label = fullName + " - " + annivYears + yearSuffix + " Work Anniversary (" + timeLabel + ")";
                    suggestedTitle = "🌟 Celebrating " + emp.getFirstName() + "'s " + annivYears + yearSuffix + " Work Anniversary!";
                    suggestedSub = "Honoring " + annivYears + " years of impactful contributions and leadership at our company!";
                    notifTitle = "🌟 " + (annivDays == 0 ? "Today marks " : "Tomorrow marks ") + fullName + "'s " + annivYears + yearSuffix + " Anniversary!";
                    notifBody = "Send your congratulations to " + emp.getFirstName() + " in Engage Hub! 🎉";
                }

                result.add(MilestoneEmployeeDto.builder()
                        .id(emp.getId())
                        .fullName(fullName)
                        .email(emp.getEmail())
                        .department(emp.getDepartment())
                        .designation(emp.getDesignation())
                        .dateOfBirth(emp.getDateOfBirth())
                        .joiningDate(emp.getJoiningDate())
                        .isBirthdayUpcoming(isBdayUpcoming)
                        .isAnniversaryUpcoming(isAnnivUpcoming)
                        .upcomingBirthdayDays(bdayDays >= 0 ? bdayDays : null)
                        .upcomingAnniversaryDays(annivDays >= 0 ? annivDays : null)
                        .anniversaryYears(annivYears > 0 ? annivYears : null)
                        .milestoneLabel(label)
                        .suggestedTitle(suggestedTitle)
                        .suggestedSubtitle(suggestedSub)
                        .suggestedNotificationTitle(notifTitle)
                        .suggestedNotificationBody(notifBody)
                        .build());
            }
        }

        result.sort(Comparator.comparingInt(m -> Math.min(
                m.getUpcomingBirthdayDays() != null ? m.getUpcomingBirthdayDays() : 999,
                m.getUpcomingAnniversaryDays() != null ? m.getUpcomingAnniversaryDays() : 999
        )));

        return result;
    }

    private String getOrdinalSuffix(int number) {
        if (number >= 11 && number <= 13) return "th";
        return switch (number % 10) {
            case 1 -> "st";
            case 2 -> "nd";
            case 3 -> "rd";
            default -> "th";
        };
    }

    private LocalDate safeWithYear(LocalDate date, int targetYear) {
        if (date == null) return null;
        if (date.getMonthValue() == 2 && date.getDayOfMonth() == 29 && !java.time.Year.isLeap(targetYear)) {
            return LocalDate.of(targetYear, 2, 28);
        }
        return date.withYear(targetYear);
    }

    private void checkActiveBannerCap() {
        LocalDateTime now = LocalDateTime.now();
        long activeCount = bannerRepository.countByIsActiveTrueAndStartDateLessThanEqualAndExpiryDateGreaterThanEqual(now, now);
        if (activeCount >= MAX_ACTIVE_BANNERS_LIMIT) {
            throw new IllegalStateException("Maximum limit of " + MAX_ACTIVE_BANNERS_LIMIT +
                    " active banners reached. Please expire or deactivate existing banners before activating new ones.");
        }
    }

    private boolean matchesDepartment(String bannerDept, String userDept) {
        if (bannerDept == null || bannerDept.trim().isEmpty() || "ALL".equalsIgnoreCase(bannerDept.trim())) {
            return true;
        }
        if (userDept == null || userDept.trim().isEmpty()) {
            return false;
        }
        return bannerDept.trim().equalsIgnoreCase(userDept.trim());
    }

    private void validateDates(LocalDateTime startDate, LocalDateTime expiryDate) {
        if (startDate == null || expiryDate == null) {
            throw new IllegalArgumentException("Start date and expiry date are required.");
        }
        if (!startDate.isBefore(expiryDate)) {
            throw new IllegalArgumentException("Start date must be strictly before expiry date.");
        }
    }

    private BannerCategory resolveCategory(BannerCategory requested, BannerType type, CelebrationType celebType) {
        if (requested != null) return requested;
        if (type == BannerType.CELEBRATION) {
            if (celebType == CelebrationType.BIRTHDAY) return BannerCategory.BIRTHDAY;
            return BannerCategory.CELEBRATION;
        }
        return BannerCategory.ANNOUNCEMENT;
    }

    private String sanitizeText(String text) {
        if (text == null) return null;
        String current = text;
        String previous;
        int iterations = 0;
        do {
            previous = current;
            current = NESTED_SCRIPT_PATTERN.matcher(current).replaceAll("<script>");
            current = SCRIPT_BLOCK_PATTERN.matcher(current).replaceAll("");
            current = DANGLING_SCRIPT_PATTERN.matcher(current).replaceAll("");
            current = SCRIPT_TAG_PATTERN.matcher(current).replaceAll("");
            iterations++;
        } while (!current.equals(previous) && iterations < 5);

        String cleaned = HTML_TAG_PATTERN.matcher(current).replaceAll("").trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private String sanitizeUrl(String url) {
        if (url == null || url.trim().isEmpty()) return null;
        String trimmed = url.trim();
        if (trimmed.toLowerCase().startsWith("javascript:") ||
            trimmed.toLowerCase().startsWith("data:") ||
            trimmed.toLowerCase().startsWith("vbscript:") ||
            trimmed.toLowerCase().startsWith("file:") ||
            trimmed.startsWith("//")) {
            throw new IllegalArgumentException("Invalid URL protocol. Only HTTP, HTTPS, and internal application paths are permitted.");
        }
        if (!VALID_URL_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid URL format. Must be a valid HTTP, HTTPS, or internal path address.");
        }
        return trimmed;
    }

    private String cleanDepartment(String dept) {
        if (dept == null || dept.trim().isEmpty() || "ALL".equalsIgnoreCase(dept.trim())) {
            return null;
        }
        return dept.trim();
    }

    /**
     * High-speed 2-Query Batch Reaction Pipeline ($O(1)$ database trips).
     * Populates live aggregated counts and caller-specific reactions across all banners in a single pass.
     */
    private List<BannerDto> mapToDtoBatch(List<Banner> banners, Long currentEmployeeId) {
        if (banners == null || banners.isEmpty()) {
            return List.of();
        }

        List<Long> bannerIds = banners.stream().map(Banner::getId).toList();

        // Batch Query 1: Grouped counts per banner and reaction type
        List<BannerReactionCountProjection> countProjections = bannerReactionRepository.countReactionsByBannerIds(bannerIds);
        Map<Long, Map<String, Long>> countsByBanner = new HashMap<>();
        Map<Long, Long> totalReactionsByBanner = new HashMap<>();

        for (BannerReactionCountProjection p : countProjections) {
            countsByBanner.computeIfAbsent(p.getBannerId(), k -> {
                Map<String, Long> initial = new LinkedHashMap<>();
                for (BannerReactionType t : BannerReactionType.values()) {
                    initial.put(t.name(), 0L);
                }
                return initial;
            }).put(p.getReactionType().name(), p.getCount());

            totalReactionsByBanner.merge(p.getBannerId(), p.getCount(), Long::sum);
        }

        // Batch Query 2: Caller-specific reactions
        Map<Long, Set<String>> userReactionsByBanner = new HashMap<>();
        if (currentEmployeeId != null) {
            List<BannerReaction> callerReactions = bannerReactionRepository.findByBannerIdsAndEmployeeId(bannerIds, currentEmployeeId);
            for (BannerReaction r : callerReactions) {
                userReactionsByBanner.computeIfAbsent(r.getBannerId(), k -> new LinkedHashSet<>())
                        .add(r.getReactionType().name());
            }
        }

        // Target employee names lookup in batch
        List<Long> targetEmpIds = banners.stream()
                .map(Banner::getTargetEmployeeId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        Map<Long, String> empNames = new HashMap<>();
        if (!targetEmpIds.isEmpty()) {
            List<Employee> emps = employeeRepository.findAllById(targetEmpIds);
            for (Employee e : emps) {
                String fullName = ((e.getFirstName() != null ? e.getFirstName() : "") + " " +
                        (e.getLastName() != null ? e.getLastName() : "")).trim();
                empNames.put(e.getId(), fullName.isEmpty() ? e.getEmail() : fullName);
            }
        }

        LocalDateTime now = LocalDateTime.now();

        return banners.stream().map(b -> {
            boolean isActive = Boolean.TRUE.equals(b.getIsActive());
            boolean isExpired = b.getExpiryDate() != null && now.isAfter(b.getExpiryDate());
            boolean isScheduled = b.getStartDate() != null && now.isBefore(b.getStartDate());
            boolean isCurrentlyActive = isActive && !isExpired && !isScheduled;

            Map<String, Long> reactionCounts = countsByBanner.computeIfAbsent(b.getId(), k -> {
                Map<String, Long> initial = new LinkedHashMap<>();
                for (BannerReactionType t : BannerReactionType.values()) {
                    initial.put(t.name(), 0L);
                }
                return initial;
            });
            Set<String> userReactions = userReactionsByBanner.getOrDefault(b.getId(), Set.of());
            long total = totalReactionsByBanner.getOrDefault(b.getId(), 0L);
            String targetEmpName = b.getTargetEmployeeId() != null ? empNames.get(b.getTargetEmployeeId()) : null;

            return BannerDto.builder()
                    .id(b.getId())
                    .title(b.getTitle())
                    .subtitle(b.getSubtitle())
                    .category(b.getCategory())
                    .bannerType(b.getBannerType())
                    .celebrationType(b.getCelebrationType())
                    .targetEmployeeId(b.getTargetEmployeeId())
                    .targetEmployeeName(targetEmpName)
                    .imageUrl(b.getImageUrl())
                    .actionUrl(b.getActionUrl())
                    .actionButtonText(b.getActionButtonText())
                    .backgroundGradient(b.getBackgroundGradient())
                    .targetDepartment(b.getTargetDepartment())
                    .startDate(b.getStartDate())
                    .expiryDate(b.getExpiryDate())
                    .displayOrder(b.getDisplayOrder())
                    .isActive(b.getIsActive())
                    .createdById(b.getCreatedById())
                    .createdByEmail(b.getCreatedByEmail())
                    .createdAt(b.getCreatedAt())
                    .updatedAt(b.getUpdatedAt())
                    .version(b.getVersion())
                    .isCurrentlyActive(isCurrentlyActive)
                    .isExpired(isExpired)
                    .isScheduled(isScheduled)
                    .reactionCounts(reactionCounts)
                    .userReactions(userReactions)
                    .totalReactions(total)
                    .build();
        }).toList();
    }

    /**
     * Dispatches personalized dual-audience push notifications:
     * 1. Direct celebratory notification to target celebrant (if milestone)
     * 2. Call-to-action notification to team / department peers
     */
    /**
     * Dispatches personalized push notifications:
     * - If startDate is in the future (scheduled post), queues in outbox table with scheduledAt = banner.startDate.
     * - If startDate is now/past (live post), immediately sends via pushNotificationService.
     * - Supports custom notification title and body configured by the creator.
     */
    private void dispatchBannerPushNotification(Banner banner, Boolean sendPushNotification, String customTitle, String customBody) {
        if (banner == null || !Boolean.TRUE.equals(banner.getIsActive())) {
            return;
        }
        if (Boolean.FALSE.equals(sendPushNotification)) {
            log.info("[BannerServiceImpl] Push notification opted-out for bannerId={}", banner.getId());
            return;
        }

        Map<String, String> data = new HashMap<>();
        data.put("bannerId", String.valueOf(banner.getId()));
        data.put("bannerType", banner.getBannerType() != null ? banner.getBannerType().name() : "NEWS");
        data.put("click_action", "FLUTTER_NOTIFICATION_CLICK");
        data.put("route", "/engage");

        LocalDateTime now = LocalDateTime.now();
        boolean isScheduledFuture = banner.getStartDate() != null && banner.getStartDate().isAfter(now);

        if (banner.getBannerType() == BannerType.CELEBRATION && banner.getTargetEmployeeId() != null) {
            Long celebrantId = banner.getTargetEmployeeId();
            Optional<Employee> celebrantOpt = employeeRepository.findById(celebrantId);
            String celebrantName = celebrantOpt.map(e -> e.getFirstName() + " " + e.getLastName()).orElse("Colleague");

            boolean isBirthday = banner.getCelebrationType() == CelebrationType.BIRTHDAY;
            boolean isAnniversary = banner.getCelebrationType() == CelebrationType.ANNIVERSARY;

            // 1. Direct Celebrant Message
            String celebrantTitle = isBirthday
                    ? "🎂 Happy Birthday, " + celebrantOpt.map(Employee::getFirstName).orElse(celebrantName) + "!"
                    : isAnniversary
                    ? "🌟 Happy Work Anniversary, " + celebrantOpt.map(Employee::getFirstName).orElse(celebrantName) + "!"
                    : "🎉 Congratulations, " + celebrantOpt.map(Employee::getFirstName).orElse(celebrantName) + "!";

            String celebrantBody = isBirthday
                    ? "Wishing you an extraordinary year ahead filled with happiness and success from the entire team!"
                    : isAnniversary
                    ? "Thank you for being such an impactful part of our journey. Cheers to many more milestones together!"
                    : banner.getTitle();

            // 2. Peer Broadcast Message (customizable title & body)
            String peerTitle = (customTitle != null && !customTitle.isBlank())
                    ? customTitle.trim()
                    : (isBirthday
                        ? "🎂 Today is " + celebrantName + "'s Birthday!"
                        : isAnniversary
                        ? "🌟 Celebrating " + celebrantName + "'s Work Anniversary!"
                        : "🎉 Special Celebration for " + celebrantName + "!");

            String peerBody = (customBody != null && !customBody.isBlank())
                    ? customBody.trim()
                    : "Drop your wishes and celebrate together in Engage Hub! 🥳";

            if (isScheduledFuture) {
                // Queue both for future delivery
                outboxNotificationService.enqueueNotification(banner.getId(), celebrantId, null, celebrantTitle, celebrantBody, data, banner.getStartDate());
                outboxNotificationService.enqueueNotification(banner.getId(), null, banner.getTargetDepartment(), peerTitle, peerBody, data, banner.getStartDate());
                log.info("[BannerServiceImpl] Queued scheduled celebration push notifications for bannerId={} at {}", banner.getId(), banner.getStartDate());
            } else {
                // Immediate delivery (Option A) - defer FCM HTTP calls until after DB commit & run asynchronously
                LocalDate today = LocalDate.now();
                List<Long> peerIds;
                if (banner.getTargetDepartment() != null && !banner.getTargetDepartment().isBlank()) {
                    peerIds = employeeRepository.findActiveEmployeeIdsByDepartment(banner.getTargetDepartment().trim(), today)
                            .stream()
                            .filter(id -> !id.equals(celebrantId))
                            .toList();
                } else {
                    peerIds = employeeRepository.findActiveEmployeeIds(today)
                            .stream()
                            .filter(id -> !id.equals(celebrantId))
                            .toList();
                }

                Long bannerId = banner.getId();
                runAfterCommitAsync(() -> {
                    pushNotificationService.sendToEmployee(celebrantId, celebrantTitle, celebrantBody, data);
                    if (!peerIds.isEmpty()) {
                        pushNotificationService.sendToEmployees(peerIds, peerTitle, peerBody, data);
                    }
                    log.info("[BannerServiceImpl] Sent immediate celebration push notifications for bannerId={}", bannerId);
                });
            }
        } else {
            // News / Company Announcement Broadcast
            String title = (customTitle != null && !customTitle.isBlank())
                    ? customTitle.trim()
                    : ("📢 " + banner.getTitle());

            String body = (customBody != null && !customBody.isBlank())
                    ? customBody.trim()
                    : ((banner.getSubtitle() != null && !banner.getSubtitle().isBlank())
                        ? banner.getSubtitle()
                        : "Check out the latest company announcement in Engage Hub!");

            if (isScheduledFuture) {
                outboxNotificationService.enqueueNotification(banner.getId(), null, banner.getTargetDepartment(), title, body, data, banner.getStartDate());
                log.info("[BannerServiceImpl] Queued scheduled announcement push notification for bannerId={} at {}", banner.getId(), banner.getStartDate());
            } else {
                Long bannerId = banner.getId();
                String targetDept = banner.getTargetDepartment();
                List<Long> empIds = (targetDept != null && !targetDept.isBlank())
                        ? employeeRepository.findActiveEmployeeIdsByDepartment(targetDept.trim(), LocalDate.now())
                        : List.of();
                runAfterCommitAsync(() -> {
                    if (targetDept != null && !targetDept.isBlank()) {
                        if (!empIds.isEmpty()) {
                            pushNotificationService.sendToEmployees(empIds, title, body, data);
                        }
                    } else {
                        pushNotificationService.broadcastToAll(title, body, data);
                    }
                    log.info("[BannerServiceImpl] Sent immediate announcement push notification for bannerId={}", bannerId);
                });
            }
        }
    }

    private void runAfterCommitAsync(Runnable task) {
        Runnable asyncTask = () -> java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                task.run();
            } catch (Exception e) {
                log.error("[BannerServiceImpl] Async push notification error: {}", e.getMessage(), e);
            }
        });
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            asyncTask.run();
                        }
                    }
            );
        } else {
            asyncTask.run();
        }
    }

    private void validateBannerAccessible(Banner banner, Long employeeId) {
        if (employeeId == null) {
            throw new org.springframework.security.access.AccessDeniedException("Authentication required to access banner.");
        }
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));
        String role = employee.getSystemRole() != null ? employee.getSystemRole() : employee.getRole();
        if (role != null && ("SUPER_ADMIN".equalsIgnoreCase(role) || "ADMIN".equalsIgnoreCase(role) || "HR".equalsIgnoreCase(role))) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        if (!Boolean.TRUE.equals(banner.getIsActive())
                || (banner.getStartDate() != null && now.isBefore(banner.getStartDate()))
                || (banner.getExpiryDate() != null && now.isAfter(banner.getExpiryDate()))
                || !matchesDepartment(banner.getTargetDepartment(), employee.getDepartment())) {
            throw new org.springframework.security.access.AccessDeniedException("You do not have access to this banner.");
        }
    }
}

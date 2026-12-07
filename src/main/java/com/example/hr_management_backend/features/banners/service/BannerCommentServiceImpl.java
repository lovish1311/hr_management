package com.example.hr_management_backend.features.banners.service;

import com.example.hr_management_backend.core.exception.ResourceNotFoundException;
import com.example.hr_management_backend.features.banners.dto.BannerCommentDto;
import com.example.hr_management_backend.features.banners.dto.BannerCommentThreadDto;
import com.example.hr_management_backend.features.banners.dto.CreateCommentRequest;
import com.example.hr_management_backend.features.banners.model.Banner;
import com.example.hr_management_backend.features.banners.model.BannerComment;
import com.example.hr_management_backend.features.banners.model.BannerCommentReaction;
import com.example.hr_management_backend.features.banners.model.BannerReactionType;
import com.example.hr_management_backend.features.banners.repository.BannerCommentReactionRepository;
import com.example.hr_management_backend.features.banners.repository.BannerCommentRepository;
import com.example.hr_management_backend.features.banners.repository.BannerRepository;
import com.example.hr_management_backend.features.banners.websocket.BannerCommentWebSocketSessionManager;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class BannerCommentServiceImpl implements BannerCommentService {

    private final BannerCommentRepository bannerCommentRepository;
    private final BannerCommentReactionRepository bannerCommentReactionRepository;
    private final BannerRepository bannerRepository;
    private final EmployeeRepository employeeRepository;
    private final BannerCommentWebSocketSessionManager webSocketSessionManager;
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;

    @Override
    @Transactional(readOnly = true)
    public BannerCommentThreadDto getThread(Long bannerId, Long currentEmployeeId, String sortBy) {
        Banner banner = bannerRepository.findById(bannerId)
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found with id: " + bannerId));
        validateBannerAccessible(banner, currentEmployeeId);

        // 1. Single indexed query to load all comments and replies for this banner
        List<BannerComment> allComments = bannerCommentRepository.findByBannerIdOrderByCreatedAtAsc(bannerId);

        if (allComments.isEmpty()) {
            return BannerCommentThreadDto.builder()
                    .bannerId(bannerId)
                    .totalComments(0)
                    .replierNames(Collections.emptyList())
                    .otherReplierCount(0)
                    .comments(Collections.emptyList())
                    .build();
        }

        List<Long> commentIds = allComments.stream().map(BannerComment::getId).toList();

        // 2. Single indexed query to batch load all reactions for all comments in thread (no N+1)
        List<BannerCommentReaction> allReactions = bannerCommentReactionRepository.findByCommentIdIn(commentIds);

        Map<Long, Map<String, Long>> reactionCountsByComment = new HashMap<>();
        Map<Long, Set<String>> userReactionsByComment = new HashMap<>();

        for (BannerCommentReaction r : allReactions) {
            String reactionTypeName = r.getReactionType().name();
            reactionCountsByComment
                    .computeIfAbsent(r.getCommentId(), k -> new LinkedHashMap<>())
                    .merge(reactionTypeName, 1L, Long::sum);

            if (currentEmployeeId != null && currentEmployeeId.equals(r.getEmployeeId())) {
                userReactionsByComment
                        .computeIfAbsent(r.getCommentId(), k -> new LinkedHashSet<>())
                        .add(reactionTypeName);
            }
        }

        // 2b. Batch load latest employee profile pictures to resolve any past comments where authorProfilePicture is null,
        // or where an employee updated their avatar since the comment was created (avoids N+1 query).
        Set<Long> authorIds = allComments.stream()
                .map(BannerComment::getEmployeeId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Map<Long, String> employeeAvatarMap = new HashMap<>();
        if (!authorIds.isEmpty()) {
            List<Employee> authors = employeeRepository.findAllById(authorIds);
            for (Employee emp : authors) {
                if (emp.getProfilePictureUrl() != null && !emp.getProfilePictureUrl().isBlank()) {
                    employeeAvatarMap.put(emp.getId(), emp.getProfilePictureUrl());
                }
            }
        }

        // 3. Build DTO map
        Map<Long, BannerCommentDto> dtoMap = new LinkedHashMap<>();
        for (BannerComment c : allComments) {
            Map<String, Long> counts = reactionCountsByComment.getOrDefault(c.getId(), Collections.emptyMap());
            long totalReactions = counts.values().stream().mapToLong(Long::longValue).sum();

            String effectiveAvatar = c.getAuthorProfilePicture();
            if (effectiveAvatar == null || effectiveAvatar.isBlank()) {
                effectiveAvatar = employeeAvatarMap.get(c.getEmployeeId());
            } else if (employeeAvatarMap.containsKey(c.getEmployeeId())) {
                effectiveAvatar = employeeAvatarMap.get(c.getEmployeeId());
            }

            BannerCommentDto dto = BannerCommentDto.builder()
                    .id(c.getId())
                    .bannerId(c.getBannerId())
                    .parentCommentId(c.getParentCommentId())
                    .employeeId(c.getEmployeeId())
                    .authorName(c.getAuthorName())
                    .authorEmail(c.getAuthorEmail())
                    .authorDepartment(c.getAuthorDepartment())
                    .authorProfilePicture(effectiveAvatar)
                    .content(Boolean.TRUE.equals(c.getIsDeleted()) ? "This comment was deleted." : c.getContent())
                    .isPinned(c.getIsPinned())
                    .pinnedBy(c.getPinnedBy())
                    .pinnedAt(c.getPinnedAt())
                    .isDeleted(c.getIsDeleted())
                    .createdAt(c.getCreatedAt())
                    .updatedAt(c.getUpdatedAt())
                    .reactionCounts(counts)
                    .userReactions(userReactionsByComment.getOrDefault(c.getId(), Collections.emptySet()))
                    .totalReactions(totalReactions)
                    .replyCount(0)
                    .replies(new ArrayList<>())
                    .build();

            dtoMap.put(c.getId(), dto);
        }

        // 4. Assemble hierarchical tree (parent-child relationship)
        List<BannerCommentDto> topLevelComments = new ArrayList<>();
        for (BannerCommentDto dto : dtoMap.values()) {
            if (dto.getParentCommentId() != null && dtoMap.containsKey(dto.getParentCommentId())) {
                BannerCommentDto parent = dtoMap.get(dto.getParentCommentId());
                parent.getReplies().add(dto);
                parent.setReplyCount(parent.getReplyCount() + 1);
            } else {
                topLevelComments.add(dto);
            }
        }

        // 5. Sort top-level comments according to selected filter (with pinned comments always at top)
        List<BannerCommentDto> pinnedList = new ArrayList<>();
        List<BannerCommentDto> unpinnedList = new ArrayList<>();

        for (BannerCommentDto c : topLevelComments) {
            if (Boolean.TRUE.equals(c.getIsPinned())) {
                pinnedList.add(c);
            } else {
                unpinnedList.add(c);
            }
        }

        String normalizedSort = (sortBy != null && !sortBy.isBlank()) ? sortBy.trim().toUpperCase() : "LATEST";
        Comparator<BannerCommentDto> comparator = switch (normalizedSort) {
            case "OLDEST" -> Comparator.comparing(BannerCommentDto::getCreatedAt);
            case "MOST_LIKED" -> Comparator.comparing(BannerCommentDto::getTotalReactions).reversed()
                    .thenComparing(BannerCommentDto::getCreatedAt, Comparator.reverseOrder());
            case "MOST_REPLIED" -> Comparator.comparing(BannerCommentDto::getReplyCount).reversed()
                    .thenComparing(BannerCommentDto::getCreatedAt, Comparator.reverseOrder());
            default -> Comparator.comparing(BannerCommentDto::getCreatedAt).reversed(); // LATEST
        };

        unpinnedList.sort(comparator);
        pinnedList.sort(Comparator.comparing(BannerCommentDto::getPinnedAt, Comparator.nullsLast(Comparator.reverseOrder())));

        List<BannerCommentDto> sortedTopLevel = new ArrayList<>(pinnedList);
        sortedTopLevel.addAll(unpinnedList);

        // 6. Extract Teams collapsed pill preview metadata (distinct replier names)
        List<String> distinctNames = allComments.stream()
                .filter(c -> !Boolean.TRUE.equals(c.getIsDeleted()))
                .map(BannerComment::getAuthorName)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());

        List<String> previewNames = distinctNames.stream().limit(3).toList();
        int otherCount = Math.max(0, distinctNames.size() - 3);

        return BannerCommentThreadDto.builder()
                .bannerId(bannerId)
                .totalComments((int) allComments.stream().filter(c -> !Boolean.TRUE.equals(c.getIsDeleted())).count())
                .replierNames(previewNames)
                .otherReplierCount(otherCount)
                .comments(sortedTopLevel)
                .build();
    }

    @Override
    @Transactional
    public BannerCommentDto addComment(Long bannerId, CreateCommentRequest request, Long employeeId) {
        Banner banner = bannerRepository.findById(bannerId)
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found with id: " + bannerId));

        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));

        validateBannerAccessible(banner, employee);

        if (request.getParentCommentId() != null) {
            BannerComment parent = bannerCommentRepository.findById(request.getParentCommentId())
                    .orElseThrow(() -> new ResourceNotFoundException("Parent comment not found with id: " + request.getParentCommentId()));

            if (!bannerId.equals(parent.getBannerId())) {
                throw new IllegalArgumentException("Parent comment does not belong to the target banner.");
            }
            if (Boolean.TRUE.equals(parent.getIsDeleted())) {
                throw new IllegalArgumentException("Cannot reply to a deleted comment.");
            }
        }

        String cleanContent = sanitizeText(request.getContent());
        if (cleanContent == null || cleanContent.isBlank()) {
            throw new IllegalArgumentException("Comment content cannot be empty or contain only HTML tags.");
        }

        BannerComment comment = BannerComment.builder()
                .bannerId(bannerId)
                .parentCommentId(request.getParentCommentId())
                .employeeId(employeeId)
                .authorName(employee.getName())
                .authorEmail(employee.getEmail())
                .authorDepartment(employee.getDepartment())
                .authorProfilePicture(employee.getProfilePictureUrl())
                .content(cleanContent)
                .isPinned(false)
                .isDeleted(false)
                .build();

        BannerComment saved = bannerCommentRepository.save(comment);
        log.info("[BannerCommentService] Added comment id={} to bannerId={}, parentId={}, author={}",
                saved.getId(), bannerId, saved.getParentCommentId(), saved.getAuthorName());

        BannerCommentDto dto = BannerCommentDto.builder()
                .id(saved.getId())
                .bannerId(saved.getBannerId())
                .parentCommentId(saved.getParentCommentId())
                .employeeId(saved.getEmployeeId())
                .authorName(saved.getAuthorName())
                .authorEmail(saved.getAuthorEmail())
                .authorDepartment(saved.getAuthorDepartment())
                .authorProfilePicture(saved.getAuthorProfilePicture())
                .content(saved.getContent())
                .isPinned(saved.getIsPinned())
                .isDeleted(saved.getIsDeleted())
                .createdAt(saved.getCreatedAt())
                .replyCount(0)
                .replies(new ArrayList<>())
                .build();

        // Broadcast live real-time event to all connected WebSocket clients after commit
        broadcastAfterCommit(bannerId, Map.of(
                "type", "COMMENT_ADDED",
                "bannerId", bannerId,
                "comment", dto
        ));

        return dto;
    }

    @Override
    @Transactional
    public BannerCommentDto toggleReaction(Long commentId, BannerReactionType reactionType, Long employeeId, String action) {
        BannerComment comment = bannerCommentRepository.findById(commentId)
                .orElseThrow(() -> new ResourceNotFoundException("Comment not found with id: " + commentId));

        Banner banner = bannerRepository.findById(comment.getBannerId())
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found with id: " + comment.getBannerId()));
        validateBannerAccessible(banner, employeeId);

        if (Boolean.TRUE.equals(comment.getIsDeleted())) {
            throw new IllegalArgumentException("Cannot react to a deleted comment.");
        }

        Optional<BannerCommentReaction> existing = bannerCommentReactionRepository
                .findByCommentIdAndEmployeeIdAndReactionType(commentId, employeeId, reactionType);

        String resolvedAction = (action != null && !action.isBlank()) ? action.trim().toUpperCase() : "TOGGLE";

        if ("ADD".equals(resolvedAction)) {
            if (existing.isEmpty()) {
                insertReactionIdempotent(commentId, employeeId, reactionType);
            }
        } else if ("REMOVE".equals(resolvedAction)) {
            existing.ifPresent(bannerCommentReactionRepository::delete);
        } else { // TOGGLE
            if (existing.isPresent()) {
                bannerCommentReactionRepository.delete(existing.get());
            } else {
                insertReactionIdempotent(commentId, employeeId, reactionType);
            }
        }

        // Fetch refreshed reactions for this comment
        List<BannerCommentReaction> reactions = bannerCommentReactionRepository.findByCommentIdIn(List.of(commentId));
        Map<String, Long> counts = new LinkedHashMap<>();
        Set<String> userReactions = new LinkedHashSet<>();

        for (BannerCommentReaction r : reactions) {
            counts.merge(r.getReactionType().name(), 1L, Long::sum);
            if (employeeId.equals(r.getEmployeeId())) {
                userReactions.add(r.getReactionType().name());
            }
        }

        long totalReactions = counts.values().stream().mapToLong(Long::longValue).sum();

        BannerCommentDto dto = BannerCommentDto.builder()
                .id(comment.getId())
                .bannerId(comment.getBannerId())
                .parentCommentId(comment.getParentCommentId())
                .reactionCounts(counts)
                .userReactions(userReactions)
                .totalReactions(totalReactions)
                .build();

        // Broadcast live real-time event to all connected WebSocket clients
        broadcastAfterCommit(comment.getBannerId(), Map.of(
                "type", "COMMENT_REACTED",
                "bannerId", comment.getBannerId(),
                "commentId", commentId,
                "reactionCounts", counts,
                "totalReactions", totalReactions
        ));

        return dto;
    }

    private void insertReactionIdempotent(Long commentId, Long employeeId, BannerReactionType reactionType) {
        try {
            org.springframework.transaction.support.TransactionTemplate requiresNewTx =
                    new org.springframework.transaction.support.TransactionTemplate(transactionManager);
            requiresNewTx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            requiresNewTx.executeWithoutResult(status -> {
                if (!bannerCommentReactionRepository.existsByCommentIdAndEmployeeIdAndReactionType(commentId, employeeId, reactionType)) {
                    BannerCommentReaction reaction = BannerCommentReaction.builder()
                            .commentId(commentId)
                            .employeeId(employeeId)
                            .reactionType(reactionType)
                            .build();
                    bannerCommentReactionRepository.saveAndFlush(reaction);
                }
            });
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            log.debug("[BannerCommentServiceImpl] Concurrent duplicate comment reaction ignored for commentId={}, employeeId={}, type={}",
                    commentId, employeeId, reactionType);
        }
    }

    @Override
    @Transactional
    public BannerCommentDto togglePin(Long commentId, Long employeeId, String actorEmail) {
        BannerComment comment = bannerCommentRepository.findById(commentId)
                .orElseThrow(() -> new ResourceNotFoundException("Comment not found with id: " + commentId));

        Banner banner = bannerRepository.findById(comment.getBannerId())
                .orElseThrow(() -> new ResourceNotFoundException("Banner not found with id: " + comment.getBannerId()));
        validateBannerAccessible(banner, employeeId);

        if (Boolean.TRUE.equals(comment.getIsDeleted())) {
            throw new IllegalArgumentException("Cannot pin a deleted comment.");
        }

        boolean newPinStatus = !Boolean.TRUE.equals(comment.getIsPinned());
        comment.setIsPinned(newPinStatus);
        comment.setPinnedBy(newPinStatus ? actorEmail : null);
        comment.setPinnedAt(newPinStatus ? LocalDateTime.now() : null);

        BannerComment saved = bannerCommentRepository.save(comment);
        log.info("[BannerCommentService] Toggled pin status on comment id={} to {} by actor={}",
                commentId, newPinStatus, actorEmail);

        // Broadcast live real-time event
        broadcastAfterCommit(comment.getBannerId(), Map.of(
                "type", "COMMENT_PINNED",
                "bannerId", comment.getBannerId(),
                "commentId", commentId,
                "isPinned", newPinStatus,
                "pinnedBy", newPinStatus ? actorEmail : ""
        ));

        return BannerCommentDto.builder()
                .id(saved.getId())
                .bannerId(saved.getBannerId())
                .isPinned(saved.getIsPinned())
                .pinnedBy(saved.getPinnedBy())
                .pinnedAt(saved.getPinnedAt())
                .build();
    }

    @Override
    @Transactional
    public void deleteComment(Long commentId, Long employeeId, String actorEmail) {
        deleteComment(commentId, employeeId, actorEmail, false);
    }

    @Override
    @Transactional
    public void deleteComment(Long commentId, Long employeeId, String actorEmail, boolean isPrivileged) {
        BannerComment comment = bannerCommentRepository.findById(commentId)
                .orElseThrow(() -> new ResourceNotFoundException("Comment not found with id: " + commentId));

        // Ownership & authority check
        boolean isOwner = employeeId != null && employeeId.equals(comment.getEmployeeId());
        if (!isOwner && !isPrivileged) {
            throw new AccessDeniedException("You do not have permission to delete this comment.");
        }

        boolean hasChildReplies = bannerCommentRepository.existsByParentCommentId(commentId);

        if (hasChildReplies) {
            // Tombstone pattern: preserve conversation continuity
            comment.setIsDeleted(true);
            comment.setContent("This comment was deleted.");
            bannerCommentRepository.save(comment);
            log.info("[BannerCommentService] Comment id={} tombstoned (has child replies). Actor={}", commentId, actorEmail);
        } else {
            // Hard delete
            bannerCommentReactionRepository.deleteByCommentIdIn(List.of(commentId));
            bannerCommentRepository.delete(comment);
            log.info("[BannerCommentService] Comment id={} permanently deleted. Actor={}", commentId, actorEmail);
        }

        // Broadcast live real-time deletion event after commit
        broadcastAfterCommit(comment.getBannerId(), Map.of(
                "type", "COMMENT_DELETED",
                "bannerId", comment.getBannerId(),
                "commentId", commentId,
                "hasChildReplies", hasChildReplies
        ));
    }

    private void validateBannerAccessible(Banner banner, Long employeeId) {
        if (employeeId == null) {
            throw new org.springframework.security.access.AccessDeniedException("Authentication required to access banner.");
        }
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with id: " + employeeId));
        validateBannerAccessible(banner, employee);
    }

    private void validateBannerAccessible(Banner banner, Employee employee) {
        String role = employee.getSystemRole() != null ? employee.getSystemRole() : employee.getRole();
        if (role != null && ("SUPER_ADMIN".equalsIgnoreCase(role) || "ADMIN".equalsIgnoreCase(role) || "HR".equalsIgnoreCase(role))) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        boolean deptMatch = banner.getTargetDepartment() == null
                || banner.getTargetDepartment().isBlank()
                || "ALL".equalsIgnoreCase(banner.getTargetDepartment().trim())
                || (employee.getDepartment() != null && banner.getTargetDepartment().trim().equalsIgnoreCase(employee.getDepartment().trim()));
        if (!Boolean.TRUE.equals(banner.getIsActive())
                || (banner.getStartDate() != null && now.isBefore(banner.getStartDate()))
                || (banner.getExpiryDate() != null && now.isAfter(banner.getExpiryDate()))
                || !deptMatch) {
            throw new org.springframework.security.access.AccessDeniedException("You do not have access to this banner.");
        }
    }

    private void broadcastAfterCommit(Long bannerId, Map<String, Object> payload) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            webSocketSessionManager.broadcastCommentEvent(bannerId, payload);
                        }
                    }
            );
        } else {
            webSocketSessionManager.broadcastCommentEvent(bannerId, payload);
        }
    }

    private String sanitizeText(String input) {
        if (input == null) {
            return null;
        }
        return input.replaceAll("<[^>]*>", "").trim();
    }
}

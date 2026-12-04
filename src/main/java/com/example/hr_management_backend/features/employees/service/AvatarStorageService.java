package com.example.hr_management_backend.features.employees.service;

import com.cloudinary.Cloudinary;
import com.cloudinary.Transformation;
import com.cloudinary.utils.ObjectUtils;
import com.example.hr_management_backend.core.exception.ResourceNotFoundException;
import com.example.hr_management_backend.features.employees.model.Employee;
import com.example.hr_management_backend.features.employees.repository.EmployeeRepository;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.UUID;

@Service
@Slf4j
public class AvatarStorageService {

    public static final long MAX_FILE_SIZE_BYTES = 2 * 1024 * 1024; // Strict 2 MB constraint

    private final Path uploadLocation;
    private final EmployeeRepository employeeRepository;

    @Autowired(required = false)
    private Cloudinary cloudinary;

    public AvatarStorageService(
            @Value("${app.avatar.upload-dir:uploads/avatars}") String uploadDir,
            EmployeeRepository employeeRepository) {
        this.uploadLocation = Paths.get(uploadDir).toAbsolutePath().normalize();
        this.employeeRepository = employeeRepository;
    }

    @PostConstruct
    public void init() {
        try {
            Files.createDirectories(this.uploadLocation);
            log.info("[AvatarStorageService] Local avatar storage initialized at: {}", this.uploadLocation);
        } catch (IOException e) {
            log.error("[AvatarStorageService] Could not initialize avatar storage directory: {}", this.uploadLocation, e);
            throw new RuntimeException("Could not initialize avatar storage directory", e);
        }
    }

    /**
     * Uploads and stores the profile picture for an employee.
     * Enforces strict 2MB limit, inspects magic bytes (JPEG/PNG/WebP), and uses deterministic Cloudinary
     * overwrite to prevent orphan storage leaks and race conditions.
     */
    @Transactional
    @org.springframework.cache.annotation.CacheEvict(value = {"employees", "employee_details"}, allEntries = true)
    public String uploadAvatar(Long employeeId, MultipartFile file) {
        validateFile(file);

        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with ID: " + employeeId));

        String canonicalExt = detectExtensionFromMagicBytes(file);
        String oldPublicId = employee.getProfilePicturePublicId();

        // ── 1. CLOUDINARY CDN EDGE FAST-PATH (DETERMINISTIC OVERWRITE) ───────────
        if (cloudinary != null) {
            String publicId = "hr_management/avatars/emp_" + employeeId;
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> uploadResult = cloudinary.uploader().upload(
                        file.getBytes(),
                        ObjectUtils.asMap(
                                "public_id", publicId,
                                "overwrite", true,
                                "invalidate", true,
                                "resource_type", "image",
                                "transformation", new Transformation<>()
                                        .width(512)
                                        .height(512)
                                        .crop("fill")
                                        .gravity("face")
                                        .quality("auto:good")
                                        .fetchFormat("webp")
                        )
                );

                String secureUrl = (String) uploadResult.get("secure_url");
                if (secureUrl != null && !secureUrl.isBlank()) {
                    // Append version or timestamp query to bypass browser aggressive caching
                    String versionedUrl = secureUrl + "?v=" + System.currentTimeMillis();
                    employee.setProfilePictureUrl(versionedUrl);
                    employee.setProfilePicturePublicId(publicId);
                    employeeRepository.save(employee);

                    log.info("[AvatarStorageService] Uploaded avatar to Cloudinary for employee {}: url={}", employeeId, versionedUrl);
                    return versionedUrl;
                }
            } catch (Exception e) {
                log.error("[AvatarStorageService] Cloudinary upload failed for employee {}, falling back to local disk: {}", employeeId, e.getMessage());
            }
        }

        // ── 2. LOCAL DISK STORAGE FALLBACK ────────────────────────────────────────
        String uniqueFilename = "emp_" + employeeId + "_" + UUID.randomUUID().toString().substring(0, 8) + canonicalExt;
        Path targetPath = this.uploadLocation.resolve(uniqueFilename).normalize();

        // Anti-path traversal guard
        if (!targetPath.startsWith(this.uploadLocation)) {
            throw new IllegalArgumentException("Invalid file path sequence.");
        }

        try (InputStream inputStream = file.getInputStream()) {
            Files.copy(inputStream, targetPath, StandardCopyOption.REPLACE_EXISTING);

            // Clean up previous local file if applicable
            if (oldPublicId != null && !oldPublicId.startsWith("hr_management/")) {
                try {
                    Path oldFile = this.uploadLocation.resolve(oldPublicId).normalize();
                    if (oldFile.startsWith(this.uploadLocation)) {
                        Files.deleteIfExists(oldFile);
                    }
                } catch (Exception ignored) {}
            }

            String localUrl = "/api/v1/employees/avatars/" + uniqueFilename;
            employee.setProfilePictureUrl(localUrl);
            employee.setProfilePicturePublicId(uniqueFilename);
            employeeRepository.save(employee);

            log.info("[AvatarStorageService] Stored avatar locally for employee {}: filename={}", employeeId, uniqueFilename);
            return localUrl;
        } catch (IOException e) {
            log.error("[AvatarStorageService] Failed to store avatar on disk for employee {}: {}", employeeId, e.getMessage(), e);
            throw new RuntimeException("Failed to persist avatar file.", e);
        }
    }

    /**
     * Removes the profile picture for an employee.
     */
    @Transactional
    @org.springframework.cache.annotation.CacheEvict(value = {"employees", "employee_details"}, allEntries = true)
    public void removeAvatar(Long employeeId) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found with ID: " + employeeId));

        String publicId = employee.getProfilePicturePublicId();
        if (publicId != null && !publicId.isBlank()) {
            if (cloudinary != null && publicId.startsWith("hr_management/")) {
                try {
                    cloudinary.uploader().destroy(publicId, ObjectUtils.emptyMap());
                    log.info("[AvatarStorageService] Destroyed Cloudinary avatar asset: {}", publicId);
                } catch (Exception e) {
                    log.warn("[AvatarStorageService] Could not destroy Cloudinary asset {}: {}", publicId, e.getMessage());
                }
            } else {
                try {
                    Path localFile = this.uploadLocation.resolve(publicId).normalize();
                    if (localFile.startsWith(this.uploadLocation)) {
                        Files.deleteIfExists(localFile);
                    }
                } catch (Exception ignored) {}
            }
        }

        employee.setProfilePictureUrl(null);
        employee.setProfilePicturePublicId(null);
        employeeRepository.save(employee);
        log.info("[AvatarStorageService] Removed avatar for employee {}", employeeId);
    }

    /**
     * Serves local fallback avatar resource safely with traversal guards.
     */
    public Resource loadAvatarAsResource(String filename) {
        if (filename == null || !filename.matches("^[a-zA-Z0-9_\\-\\.]+$") || filename.contains("..")) {
            throw new IllegalArgumentException("Invalid file path sequence.");
        }
        try {
            Path filePath = this.uploadLocation.resolve(filename).normalize();
            if (!filePath.startsWith(this.uploadLocation)) {
                throw new IllegalArgumentException("Invalid file path sequence.");
            }
            Resource resource = new UrlResource(filePath.toUri());
            if (resource.exists() && resource.isReadable()) {
                return resource;
            } else {
                throw new ResourceNotFoundException("Avatar not found: " + filename);
            }
        } catch (Exception e) {
            throw new ResourceNotFoundException("Avatar not found: " + filename);
        }
    }

    private void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Cannot upload an empty image file.");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("Profile picture exceeds the maximum 2 MB limit.");
        }
    }

    private String detectExtensionFromMagicBytes(MultipartFile file) {
        try (InputStream is = file.getInputStream()) {
            byte[] header = new byte[12];
            int read = is.read(header);
            if (read < 12) {
                throw new IllegalArgumentException("Corrupted or incomplete image file.");
            }

            // JPEG: FF D8 FF
            if (header[0] == (byte) 0xFF && header[1] == (byte) 0xD8 && header[2] == (byte) 0xFF) {
                return ".jpg";
            }
            // PNG: 89 50 4E 47
            if (header[0] == (byte) 0x89 && header[1] == (byte) 0x50 && header[2] == (byte) 0x4E && header[3] == (byte) 0x47) {
                return ".png";
            }
            // WebP: RIFF ... WEBP
            if (header[0] == (byte) 'R' && header[1] == (byte) 'I' && header[2] == (byte) 'F' && header[3] == (byte) 'F'
                    && header[8] == (byte) 'W' && header[9] == (byte) 'E' && header[10] == (byte) 'B' && header[11] == (byte) 'P') {
                return ".webp";
            }

            throw new IllegalArgumentException("Invalid image format. Only JPEG, PNG, and WebP files are allowed.");
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read image byte stream.", e);
        }
    }
}

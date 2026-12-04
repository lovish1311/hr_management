package com.example.hr_management_backend.features.settings.service;

import com.example.hr_management_backend.features.settings.model.Setting;
import com.example.hr_management_backend.features.settings.repository.SettingRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class SettingsService {

    private final SettingRepository settingRepository;

    @Autowired
    public SettingsService(SettingRepository settingRepository) {
        this.settingRepository = settingRepository;
    }

    @PostConstruct
    public void init() {
        saveOrUpdateDefault("theme", "light");
        saveOrUpdateDefault("companyName", "Default Corp");
        saveOrUpdateDefault("workHoursStart", "10:00");
        saveOrUpdateDefault("workHoursEnd", "19:00");
        saveOrUpdateDefault("shiftStartTime", "10:00");
        saveOrUpdateDefault("shiftEndTime", "19:00");
        saveOrUpdateDefault("lunchStartTime", "14:00");
        saveOrUpdateDefault("lunchEndTime", "15:00");
        saveOrUpdateDefault("lateArrivalGraceMinutes", "15");
        saveOrUpdateDefault("earlyOutGraceMinutes", "0");
        saveOrUpdateDefault("time_off_policy_mode", "UNITWISE");
        saveOrUpdateDefault("time_off_cycle", "Monthly");
        saveOrUpdateDefault("time_off_short_break_unit_limit", "2");
        saveOrUpdateDefault("time_off_early_out_unit_limit", "2");
        saveOrUpdateDefault("time_off_late_arrival_unit_limit", "2");
        saveOrUpdateDefault("time_off_hourly_limit", "2");
        saveOrUpdateDefault("restricted_holiday_allowance", "2");
    }

    private void saveOrUpdateDefault(String key, String defaultValue) {
        if (settingRepository.findById(key).isEmpty()) {
            settingRepository.save(new Setting(key, defaultValue));
        }
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    @org.springframework.cache.annotation.Cacheable(value = "settings", key = "#key")
    public String getSetting(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Setting key must not be blank");
        }
        return settingRepository.findById(key)
                .map(Setting::getKeyValue)
                .orElse("");
    }

    @org.springframework.transaction.annotation.Transactional
    @org.springframework.cache.annotation.CacheEvict(value = "settings", allEntries = true)
    public void updateSetting(String key, String value) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Setting key must not be blank");
        }
        if (value == null) {
            throw new IllegalArgumentException("Setting value must not be null for key: " + key);
        }
        settingRepository.save(new Setting(key.trim(), value));
    }

    @org.springframework.transaction.annotation.Transactional
    @org.springframework.cache.annotation.CacheEvict(value = "settings", allEntries = true)
    public void updateSettingsBatch(Map<String, String> settings) {
        if (settings == null || settings.isEmpty()) {
            throw new IllegalArgumentException("Settings batch must not be null or empty");
        }
        List<Setting> list = settings.entrySet().stream()
                .map(e -> {
                    if (e.getKey() == null || e.getKey().isBlank()) {
                        throw new IllegalArgumentException("Setting key must not be blank");
                    }
                    if (e.getValue() == null) {
                        throw new IllegalArgumentException("Setting value must not be null for key: " + e.getKey());
                    }
                    return new Setting(e.getKey().trim(), e.getValue());
                })
                .toList();
        settingRepository.saveAll(list);
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    @org.springframework.cache.annotation.Cacheable(value = "settings", key = "'__all__'")
    public Map<String, String> getAllSettings() {
        List<Setting> settings = settingRepository.findAll();
        Map<String, String> map = new HashMap<>();
        for (Setting s : settings) {
            map.put(s.getKeyName(), s.getKeyValue());
        }
        return map;
    }
}

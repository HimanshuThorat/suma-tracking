package com.sumasoft.tracking.roster;

import com.sumasoft.tracking.notification.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import javax.sql.DataSource;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Step 48: every Friday (settings roster.reminderDay / roster.reminderHour), reminds the Project Leads of each project
 * that has a roster to import the weekly roster file, unless they already did in the last 6 days.
 */
@Configuration
public class RosterScheduler {

    private static final Logger log = LoggerFactory.getLogger(RosterScheduler.class);

    private final JdbcTemplate jdbc;
    private final NotificationService notifications;

    public RosterScheduler(DataSource dataSource, NotificationService notifications) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.notifications = notifications;
    }

    @Scheduled(initialDelay = 180_000, fixedDelay = 900_000)
    public void fridayReminder() {
        try {
            LocalDateTime now = LocalDateTime.now(RosterService.ZONE);
            String day = setting("roster.reminderDay", "FRI");
            int hour = Integer.parseInt(setting("roster.reminderHour", "10"));
            if (!now.getDayOfWeek().equals(dayOf(day)) || now.getHour() < hour) {
                return;
            }
            LocalDate today = now.toLocalDate();
            if (today.toString().equals(setting("roster.lastReminder", ""))) {
                return;
            }
            jdbc.update("INSERT INTO system_settings (setting_key, setting_value) VALUES ('roster.lastReminder', ?) "
                    + "ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value", today.toString());
            List<Long> projects = jdbc.queryForList("SELECT DISTINCT r.project_id FROM rosters r JOIN projects p ON p.id = r.project_id "
                    + "WHERE p.status = 'ACTIVE' AND r.month >= date_trunc('month', CURRENT_DATE) - interval '1 month' AND NOT EXISTS "
                    + "(SELECT 1 FROM roster_imports i WHERE i.project_id = r.project_id AND i.imported_at > now() - interval '6 days')", Long.class);
            for (Long p : projects) {
                String name = jdbc.queryForObject("SELECT project_name FROM projects WHERE id = ?", String.class, p);
                notifications.send(notifications.projectLeads(p), "ROSTER", "Friday: import the weekly roster",
                        name + ": upload this week's roster Excel file on Roster > Weekly import, so leave, UPL, OT and night shifts are counted.",
                        null, p);
            }
        } catch (RuntimeException e) {
            log.warn("Roster reminder failed", e);
        }
    }

    private String setting(String key, String fallback) {
        List<String> v = jdbc.queryForList("SELECT setting_value FROM system_settings WHERE setting_key = ?", String.class, key);
        return v.isEmpty() || v.get(0) == null ? fallback : v.get(0).trim();
    }

    private static DayOfWeek dayOf(String d) {
        for (DayOfWeek w : DayOfWeek.values()) {
            if (w.name().startsWith(d.toUpperCase(java.util.Locale.ROOT))) {
                return w;
            }
        }
        return DayOfWeek.FRIDAY;
    }
}

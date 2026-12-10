package com.sumasoft.tracking.security;

import com.sumasoft.tracking.audit.AuditService;
import com.sumasoft.tracking.auth.AccessService;
import com.sumasoft.tracking.auth.AuthenticatedUser;
import com.sumasoft.tracking.mail.MailService;
import com.sumasoft.tracking.rbac.RbacService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Login & Device Security page (Step 45).
 * Viewing: SECURITY_MONITOR (Super Admin always). Actions (revoke or trust a device, end sessions,
 * switches, close alerts): Super Admin only. Every action is written to the audit log.
 */
@Service
public class SecurityMonitorService {

    public static final String PERMISSION = "SECURITY_MONITOR";
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    private final AccessService access;
    private final RbacService rbac;
    private final AuditService audit;
    private final DeviceSecurityService devices;
    private final MailService mail;
    private final JdbcTemplate jdbc;

    public SecurityMonitorService(AccessService access, RbacService rbac, AuditService audit, DeviceSecurityService devices,
                                  MailService mail, DataSource dataSource) {
        this.access = access;
        this.rbac = rbac;
        this.audit = audit;
        this.devices = devices;
        this.mail = mail;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    public record Summary(long loginsToday, long successToday, long failedToday, long trustedDevices, long newDevices,
                          long revokedDevices, long newDeviceAttemptsToday, long openAlerts, long activeSessions,
                          boolean otpOn, boolean geoOn, boolean mailReady, String mailMode, boolean canManage, Instant serverNow) {
    }

    public record Activity(long id, Instant at, String event, Long userId, String employee, String employeeCode, String email,
                           String ip, String location, String deviceType, String os, String browser, String browserVersion,
                           String trust, Long deviceId, String reportedIp) {
    }

    public record Device(long id, long userId, String employee, String employeeCode, String email, String label, String browser,
                         String os, String deviceType, String firstIp, String lastIp, String lastLocation, Instant firstSeenAt,
                         Instant lastSeenAt, String status, String trustedBy, Instant revokedAt, String revokedBy,
                         String revokeReason, long activeSessions, long logins, String lastReportedIp) {
    }

    public record Alert(long id, Instant at, String kind, String detail, String ip, Long userId, String employee, String email,
                        Instant reviewedAt, String reviewedBy, String reviewNote) {
    }

    public record SwitchForm(Boolean newDeviceOtp, Boolean geoLookup) {
    }

    /** How much is stored, for the Clean up tab. */
    public record Storage(long historyRows, Instant historyOldest, long historyOlderThan30, long alertsOpen, long alertsClosed,
                          long devicesTotal, long devicesRevoked, long sessionsEnded) {
    }

    /** what: HISTORY, CLOSED_ALERTS, ENDED_SESSIONS or REVOKED_DEVICES. olderThanDays: HISTORY at least 30. */
    public record CleanupForm(String what, Integer olderThanDays) {
    }

    // ============================================================== reading

    @Transactional(readOnly = true)
    public Summary summary() {
        AuthenticatedUser me = view();
        Timestamp dayStart = Timestamp.from(LocalDate.now(ZONE).atStartOfDay(ZONE).toInstant());
        return new Summary(
                count("SELECT COUNT(*) FROM login_history WHERE created_at >= ? AND event IN ('LOGIN_SUCCESS','LOGIN_FAILED','LOGIN_LOCKED','LOGIN_INACTIVE','LOGIN_NO_PASSWORD')", dayStart),
                count("SELECT COUNT(*) FROM login_history WHERE created_at >= ? AND event = 'LOGIN_SUCCESS'", dayStart),
                count("SELECT COUNT(*) FROM login_history WHERE created_at >= ? AND event IN ('LOGIN_FAILED','LOGIN_LOCKED','LOGIN_INACTIVE','LOGIN_NO_PASSWORD','OTP_FAILED')", dayStart),
                count("SELECT COUNT(*) FROM security_devices WHERE status = 'TRUSTED'"),
                count("SELECT COUNT(*) FROM security_devices WHERE status = 'NEW'"),
                count("SELECT COUNT(*) FROM security_devices WHERE status = 'REVOKED'"),
                count("SELECT COUNT(*) FROM login_history WHERE created_at >= ? AND (device_trust IN ('NEW','REVOKED') OR event = 'OTP_SENT')", dayStart),
                count("SELECT COUNT(*) FROM security_alerts WHERE reviewed_at IS NULL"),
                count("SELECT COUNT(*) FROM user_sessions WHERE revoked_at IS NULL AND expires_at > now()"),
                devices.flag("security.newDeviceOtp"), devices.flag("security.geoLookup"), mail.ready(),
                mail.testMode() ? "TEST" : "REAL", access.isSuperAdmin(me), Instant.now());
    }

    /** The newest sign-in events. afterId gives only newer ones (for the live feed). */
    @Transactional(readOnly = true)
    public List<Activity> activity(Long afterId, String filter, String q, int limit) {
        view();
        StringBuilder sql = new StringBuilder("SELECT h.id, h.created_at, h.event, h.user_id, u.full_name, u.employee_code, "
                + "h.email_attempted, h.ip_address, h.location, h.device_type, h.os, h.browser, h.browser_version, h.device_trust, h.device_id, h.reported_ip "
                + "FROM login_history h LEFT JOIN users u ON u.id = h.user_id WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (afterId != null) {
            sql.append(" AND h.id > ?");
            args.add(afterId);
        }
        if ("FAILED".equals(filter)) {
            sql.append(" AND h.event IN ('LOGIN_FAILED','LOGIN_LOCKED','LOGIN_INACTIVE','LOGIN_NO_PASSWORD','OTP_FAILED')");
        } else if ("SUCCESS".equals(filter)) {
            sql.append(" AND h.event IN ('LOGIN_SUCCESS','OTP_VERIFIED')");
        } else if ("NEW_DEVICE".equals(filter)) {
            sql.append(" AND (h.device_trust IN ('NEW','REVOKED') OR h.event IN ('OTP_SENT','OTP_FAILED','OTP_VERIFIED'))");
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase(Locale.ROOT).replace("%", "").replace("_", "") + "%";
            sql.append(" AND (lower(h.email_attempted) LIKE ? OR lower(coalesce(u.full_name,'')) LIKE ? OR coalesce(h.ip_address,'') LIKE ? "
                    + "OR coalesce(h.reported_ip,'') LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY h.id DESC LIMIT ?");
        args.add(Math.max(1, Math.min(limit, 300)));
        return jdbc.query(sql.toString(), (rs, n) -> new Activity(rs.getLong("id"), ts(rs.getTimestamp("created_at")), rs.getString("event"),
                (Long) rs.getObject("user_id", Long.class), rs.getString("full_name"), rs.getString("employee_code"),
                rs.getString("email_attempted"), rs.getString("ip_address"), rs.getString("location"), rs.getString("device_type"),
                rs.getString("os"), rs.getString("browser"), rs.getString("browser_version"), rs.getString("device_trust"),
                (Long) rs.getObject("device_id", Long.class), rs.getString("reported_ip")), args.toArray());
    }

    @Transactional(readOnly = true)
    public List<Device> devices(String status, String q) {
        view();
        StringBuilder sql = new StringBuilder("SELECT d.*, u.full_name, u.employee_code, u.email, rb.full_name AS revoked_by_name, "
                + "(SELECT COUNT(*) FROM user_sessions s WHERE s.device_id = d.id AND s.revoked_at IS NULL AND s.expires_at > now()) AS active_sessions, "
                + "(SELECT COUNT(*) FROM login_history h WHERE h.device_id = d.id AND h.event = 'LOGIN_SUCCESS') AS logins "
                + "FROM security_devices d JOIN users u ON u.id = d.user_id LEFT JOIN users rb ON rb.id = d.revoked_by_user_id WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (status != null && status.matches("^(TRUSTED|NEW|REVOKED)$")) {
            sql.append(" AND d.status = ?");
            args.add(status);
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase(Locale.ROOT).replace("%", "").replace("_", "") + "%";
            sql.append(" AND (lower(u.full_name) LIKE ? OR lower(u.email) LIKE ? OR coalesce(d.last_ip,'') LIKE ? "
                    + "OR coalesce(d.last_reported_ip,'') LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY d.last_seen_at DESC LIMIT 500");
        return jdbc.query(sql.toString(), (rs, n) -> new Device(rs.getLong("id"), rs.getLong("user_id"), rs.getString("full_name"),
                rs.getString("employee_code"), rs.getString("email"), rs.getString("label"), rs.getString("browser"), rs.getString("os"),
                rs.getString("device_type"), rs.getString("first_ip"), rs.getString("last_ip"), rs.getString("last_location"),
                ts(rs.getTimestamp("first_seen_at")), ts(rs.getTimestamp("last_seen_at")), rs.getString("status"),
                rs.getString("trusted_by"), ts(rs.getTimestamp("revoked_at")), rs.getString("revoked_by_name"),
                rs.getString("revoke_reason"), rs.getLong("active_sessions"), rs.getLong("logins"), rs.getString("last_reported_ip")),
                args.toArray());
    }

    @Transactional(readOnly = true)
    public List<Alert> alerts(boolean openOnly) {
        view();
        return jdbc.query("SELECT a.*, u.full_name, rb.full_name AS reviewed_by_name FROM security_alerts a "
                        + "LEFT JOIN users u ON u.id = a.user_id LEFT JOIN users rb ON rb.id = a.reviewed_by_user_id "
                        + (openOnly ? "WHERE a.reviewed_at IS NULL " : "") + "ORDER BY a.id DESC LIMIT 200",
                (rs, n) -> new Alert(rs.getLong("id"), ts(rs.getTimestamp("created_at")), rs.getString("kind"), rs.getString("detail"),
                        rs.getString("ip_address"), (Long) rs.getObject("user_id", Long.class), rs.getString("full_name"), rs.getString("email"),
                        ts(rs.getTimestamp("reviewed_at")), rs.getString("reviewed_by_name"), rs.getString("review_note")));
    }

    // ============================================================== actions (Super Admin)

    @Transactional
    public Device revoke(long deviceId, String reason) {
        AuthenticatedUser me = manage();
        Map<String, Object> d = device(deviceId);
        if ("REVOKED".equals(d.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This device is already revoked");
        }
        String why = reason == null ? "" : reason.replaceAll("[\\p{Cntrl}]", " ").trim();
        if (why.length() < 3) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Write why you revoke this device (at least 3 characters)");
        }
        jdbc.update("UPDATE security_devices SET status = 'REVOKED', revoked_at = now(), revoked_by_user_id = ?, revoke_reason = ? WHERE id = ?",
                me.userId(), MailService.clip(why, 200), deviceId);
        int ended = jdbc.update("UPDATE user_sessions SET revoked_at = now() WHERE device_id = ? AND revoked_at IS NULL", deviceId);
        audit.record("SECURITY_DEVICE_REVOKED", "SECURITY_DEVICE", deviceId, null, null, Map.of("status", d.get("status")),
                Map.of("status", "REVOKED", "reason", MailService.clip(why, 200), "sessionsEnded", ended, "userId", d.get("user_id")));
        return find(deviceId);
    }

    @Transactional
    public Device trust(long deviceId) {
        manage();
        Map<String, Object> d = device(deviceId);
        if ("TRUSTED".equals(d.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This device is already trusted");
        }
        jdbc.update("UPDATE security_devices SET status = 'TRUSTED', trusted_by = 'ADMIN', revoked_at = NULL, revoked_by_user_id = NULL, "
                + "revoke_reason = NULL WHERE id = ?", deviceId);
        audit.record("SECURITY_DEVICE_TRUSTED", "SECURITY_DEVICE", deviceId, null, null, Map.of("status", d.get("status")),
                Map.of("status", "TRUSTED", "userId", d.get("user_id")));
        return find(deviceId);
    }

    /** Signs a person out everywhere (every open session). */
    @Transactional
    public Map<String, Object> endSessions(long userId) {
        AuthenticatedUser me = manage();
        if (userId == me.userId()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "You cannot sign yourself out here. Use Sign out.");
        }
        List<String> email = jdbc.queryForList("SELECT email FROM users WHERE id = ?", String.class, userId);
        if (email.isEmpty()) {
            throw AccessService.notFound("Employee not found");
        }
        int ended = jdbc.update("UPDATE user_sessions SET revoked_at = now() WHERE user_id = ? AND revoked_at IS NULL", userId);
        jdbc.update("INSERT INTO login_history (user_id, email_attempted, event) VALUES (?, ?, 'SESSIONS_ENDED')", userId, email.get(0));
        audit.record("SECURITY_SESSIONS_ENDED", "USER", userId, null, null, null, Map.of("sessionsEnded", ended));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sessionsEnded", ended);
        out.put("message", ended == 0 ? "This person had no open sessions." : ended + (ended == 1 ? " session was" : " sessions were") + " ended.");
        return out;
    }

    @Transactional
    public Alert review(long alertId, String note) {
        AuthenticatedUser me = manage();
        String n = note == null ? null : MailService.clip(note.replaceAll("[\\p{Cntrl}]", " ").trim(), 300);
        int done = jdbc.update("UPDATE security_alerts SET reviewed_at = now(), reviewed_by_user_id = ?, review_note = ? WHERE id = ? AND reviewed_at IS NULL",
                me.userId(), n == null || n.isEmpty() ? null : n, alertId);
        if (done == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This alert is already closed, or it does not exist");
        }
        audit.record("SECURITY_ALERT_REVIEWED", "SECURITY_ALERT", alertId, null, null, null, Map.of("note", n == null ? "" : n));
        for (Alert a : alerts(false)) {
            if (a.id() == alertId) {
                return a;
            }
        }
        throw AccessService.notFound("Alert not found");
    }

    @Transactional
    public Summary switches(SwitchForm form) {
        manage();
        Map<String, Object> after = new LinkedHashMap<>();
        if (form.newDeviceOtp() != null) {
            save("security.newDeviceOtp", form.newDeviceOtp());
            after.put("newDeviceOtp", form.newDeviceOtp());
        }
        if (form.geoLookup() != null) {
            save("security.geoLookup", form.geoLookup());
            after.put("geoLookup", form.geoLookup());
        }
        audit.record("SECURITY_SWITCHES_CHANGED", "SYSTEM_SETTINGS", null, null, null, null, after);
        return summary();
    }

    // ============================================================== permanent delete / clean up (Super Admin, Step 46)

    @Transactional(readOnly = true)
    public Storage storage() {
        manage();
        Timestamp oldest = jdbc.queryForObject("SELECT MIN(created_at) FROM login_history", Timestamp.class);
        return new Storage(
                count("SELECT COUNT(*) FROM login_history"), ts(oldest),
                count("SELECT COUNT(*) FROM login_history WHERE created_at < now() - interval '30 days'"),
                count("SELECT COUNT(*) FROM security_alerts WHERE reviewed_at IS NULL"),
                count("SELECT COUNT(*) FROM security_alerts WHERE reviewed_at IS NOT NULL"),
                count("SELECT COUNT(*) FROM security_devices"),
                count("SELECT COUNT(*) FROM security_devices WHERE status = 'REVOKED'"),
                count("SELECT COUNT(*) FROM user_sessions WHERE revoked_at IS NOT NULL OR expires_at < now()"));
    }

    /** Deletes one device for ever. Its open sessions end first. Its next sign-in counts as a new device. */
    @Transactional
    public Map<String, Object> deleteDevice(long deviceId) {
        AuthenticatedUser me = manage();
        Map<String, Object> d = device(deviceId);
        long owner = ((Number) d.get("user_id")).longValue();
        Long mine = jdbc.queryForObject("SELECT COUNT(*) FROM user_sessions WHERE device_id = ? AND user_id = ? AND revoked_at IS NULL "
                + "AND expires_at > now()", Long.class, deviceId, me.userId());
        if (owner == me.userId() && mine != null && mine > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This is the device you are using now. Sign out from it first.");
        }
        int ended = jdbc.update("UPDATE user_sessions SET revoked_at = now() WHERE device_id = ? AND revoked_at IS NULL", deviceId);
        jdbc.update("DELETE FROM security_devices WHERE id = ?", deviceId);
        audit.record("SECURITY_DEVICE_DELETED", "SECURITY_DEVICE", deviceId, null, null, Map.of("status", d.get("status"), "userId", owner),
                Map.of("deleted", true, "sessionsEnded", ended));
        return message("Device deleted for ever." + (ended == 0 ? "" : " " + ended + (ended == 1 ? " session was" : " sessions were") + " ended."),
                ended);
    }

    /** Deletes one alert for ever (open or closed). */
    @Transactional
    public Map<String, Object> deleteAlert(long alertId) {
        manage();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT kind, reviewed_at FROM security_alerts WHERE id = ?", alertId);
        if (rows.isEmpty()) {
            throw AccessService.notFound("Alert not found");
        }
        jdbc.update("DELETE FROM security_alerts WHERE id = ?", alertId);
        audit.record("SECURITY_ALERT_DELETED", "SECURITY_ALERT", alertId, null, null,
                Map.of("kind", rows.get(0).get("kind"), "closed", rows.get(0).get("reviewed_at") != null), Map.of("deleted", true));
        return message("Alert deleted.", 1);
    }

    /** Deletes many old records at once. Every clean-up is written to the audit log (which itself is never deleted). */
    @Transactional
    public Map<String, Object> cleanup(CleanupForm form) {
        manage();
        String what = form == null || form.what() == null ? "" : form.what().trim().toUpperCase(Locale.ROOT);
        int days = form == null || form.olderThanDays() == null ? 0 : form.olderThanDays();
        if (days < 0 || days > 3650) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a number of days between 0 and 3650");
        }
        int n;
        String text;
        switch (what) {
            case "HISTORY" -> {
                if (days < 30) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Sign-in history of the last 30 days is always kept. Choose 30 days or more.");
                }
                jdbc.queryForObject("SELECT set_config('suma.history_cleanup', 'on', true)", String.class);
                n = jdbc.update("DELETE FROM login_history WHERE created_at < now() - make_interval(days => ?)", days);
                jdbc.queryForObject("SELECT set_config('suma.history_cleanup', 'off', true)", String.class);
                text = n + " sign-in records older than " + days + " days were deleted.";
            }
            case "CLOSED_ALERTS" -> {
                n = jdbc.update("DELETE FROM security_alerts WHERE reviewed_at IS NOT NULL AND created_at < now() - make_interval(days => ?)", days);
                text = n + " closed alerts were deleted.";
            }
            case "ENDED_SESSIONS" -> {
                n = jdbc.update("DELETE FROM user_sessions WHERE (revoked_at IS NOT NULL OR expires_at < now()) "
                        + "AND created_at < now() - make_interval(days => ?)", days);
                text = n + " ended sessions were deleted.";
            }
            case "REVOKED_DEVICES" -> {
                jdbc.update("UPDATE user_sessions SET revoked_at = now() WHERE revoked_at IS NULL AND device_id IN "
                        + "(SELECT id FROM security_devices WHERE status = 'REVOKED')");
                n = jdbc.update("DELETE FROM security_devices WHERE status = 'REVOKED' AND coalesce(revoked_at, last_seen_at) < now() - make_interval(days => ?)", days);
                text = n + " revoked devices were deleted.";
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown clean-up");
        }
        audit.record("SECURITY_CLEANUP", "SYSTEM_SETTINGS", null, null, null, null, Map.of("what", what, "olderThanDays", days, "deleted", n));
        return message(text, n);
    }

    private static Map<String, Object> message(String text, int count) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", count);
        out.put("message", text);
        return out;
    }

    // ============================================================== helpers

    private void save(String key, boolean on) {
        jdbc.update("INSERT INTO system_settings (setting_key, setting_value) VALUES (?, ?) "
                + "ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value", key, on ? "1" : "0");
    }

    private AuthenticatedUser view() {
        AuthenticatedUser me = access.current();
        rbac.require(me, PERMISSION);
        return me;
    }

    private AuthenticatedUser manage() {
        AuthenticatedUser me = access.current();
        if (!access.isSuperAdmin(me)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Super Admin can do this");
        }
        return me;
    }

    private Map<String, Object> device(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, user_id, status FROM security_devices WHERE id = ? FOR UPDATE", id);
        if (rows.isEmpty()) {
            throw AccessService.notFound("Device not found");
        }
        return rows.get(0);
    }

    private Device find(long id) {
        for (Device d : devices(null, null)) {
            if (d.id() == id) {
                return d;
            }
        }
        throw AccessService.notFound("Device not found");
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    private static Instant ts(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}

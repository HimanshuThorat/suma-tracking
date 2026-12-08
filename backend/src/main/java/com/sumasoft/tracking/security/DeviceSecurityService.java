package com.sumasoft.tracking.security;

import com.sumasoft.tracking.mail.MailService;
import com.sumasoft.tracking.notification.NotificationService;
import com.sumasoft.tracking.settings.SettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Login & Device Security (Step 45): trusted devices, email codes for new devices, alerts, and the
 * device / browser / location details saved with every sign-in attempt.
 *
 * How a device is known: after a good sign-in the browser gets a random device token (32 bytes). Only its
 * SHA-256 fingerprint is saved. IP address and browser name are only shown, never used as proof.
 */
@Service
public class DeviceSecurityService {

    private static final Logger log = LoggerFactory.getLogger(DeviceSecurityService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    static final int OTP_MINUTES = 10;
    static final int OTP_MAX_ATTEMPTS = 5;
    static final int OTP_MAX_RESENDS = 3;
    static final int OTP_RESEND_WAIT_SECONDS = 30;

    private final MailService mail;
    private final SettingsService settings;
    private final NotificationService notifications;
    private final JdbcTemplate jdbc;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final Map<String, String[]> geoCache = new ConcurrentHashMap<>();

    public DeviceSecurityService(MailService mail, SettingsService settings, NotificationService notifications,
                                 DataSource dataSource) {
        this.mail = mail;
        this.settings = settings;
        this.notifications = notifications;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /** What happens with a sign-in whose password was right. */
    public record Gate(String kind, Long deviceId, String newDeviceToken, String trust, String challenge, String maskedEmail,
                       String message) {
        public boolean otp() {
            return "OTP".equals(kind);
        }

        public boolean blocked() {
            return "BLOCKED".equals(kind);
        }
    }

    public record Verified(long userId, long deviceId, String newDeviceToken) {
    }

    // ============================================================== the decision at sign-in

    @Transactional(propagation = Propagation.MANDATORY)
    public Gate gate(long userId, String email, String name, String rawToken, String ip, String userAgent) {
        DeviceInfo info = DeviceInfo.parse(userAgent);
        boolean otpOn = flag("security.newDeviceOtp");
        boolean mailOk = mail.ready();
        Map<String, Object> device = findDevice(rawToken);
        String location = location(ip);

        if (device != null && ((Number) device.get("user_id")).longValue() == userId) {
            long id = ((Number) device.get("id")).longValue();
            String status = (String) device.get("status");
            if ("TRUSTED".equals(status)) {
                touch(id, ip, location, info);
                newNetworkCheck(userId, email, name, ip);
                return new Gate("ALLOW", id, null, "TRUSTED", null, null, null);
            }
            if ("NEW".equals(status)) {
                if (otpOn && mailOk) {
                    return startOtp(userId, email, name, id, ip, userAgent);
                }
                touch(id, ip, location, info);
                return new Gate("ALLOW", id, null, "NEW", null, null, null);
            }
            // REVOKED: this browser was blocked by the Super Admin
            alert(userId, email, "REVOKED_DEVICE", name + " tried to sign in from a device the Super Admin revoked ("
                    + info.label() + ").", ip, true);
            if (otpOn && mailOk) {
                return startOtp(userId, email, name, null, ip, userAgent);
            }
            return new Gate("BLOCKED", id, null, "REVOKED", null, null,
                    "This device was blocked by the Super Admin. Use your usual device or ask the Super Admin.");
        }

        String sharedWith = null;
        if (device != null) {
            List<String> other = jdbc.queryForList("SELECT full_name FROM users WHERE id = ?", String.class, device.get("user_id"));
            sharedWith = other.isEmpty() ? "another person" : other.get(0);
        }
        Long devices = jdbc.queryForObject("SELECT COUNT(*) FROM security_devices WHERE user_id = ? AND status <> 'REVOKED'", Long.class, userId);
        boolean first = devices == null || devices == 0;
        if (otpOn && mailOk) {
            return startOtp(userId, email, name, null, ip, userAgent);
        }
        if (otpOn) {
            alert(userId, email, "OTP_SKIPPED", "New-device codes are on, but email is not ready, so " + name
                    + " signed in from a new device without a code (" + info.label() + ").", ip, false);
        }
        String token = newToken();
        long id = insertDevice(userId, token, info, ip, location, first ? "TRUSTED" : "NEW", first ? "FIRST" : null);
        if (!first || sharedWith != null) {
            alert(userId, email, "NEW_DEVICE", name + " signed in from a new device: " + info.label() + ", IP " + safe(ip)
                    + (location == null ? "" : ", " + location)
                    + (sharedWith == null ? "" : ". This browser was also used by " + sharedWith + "."), ip, true);
        }
        return new Gate("ALLOW", id, token, first ? "TRUSTED" : "NEW", null, null, null);
    }

    // ============================================================== email codes

    private Gate startOtp(long userId, String email, String name, Long deviceId, String ip, String userAgent) {
        String challenge = newToken();
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        jdbc.update("UPDATE security_device_otps SET used_at = now() WHERE user_id = ? AND used_at IS NULL", userId);
        jdbc.update("INSERT INTO security_device_otps (user_id, challenge_hash, code_hash, device_id, expires_at, ip_address, user_agent) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)", userId, sha256(challenge), codeHash(challenge, code), deviceId,
                Timestamp.from(Instant.now().plus(Duration.ofMinutes(OTP_MINUTES))), MailService.clip(ip, 64), MailService.clip(userAgent, 300));
        sendCode(email, name, code, ip, userAgent);
        jdbc.update("INSERT INTO login_history (user_id, email_attempted, event, ip_address, user_agent, device_id, device_trust) "
                + "VALUES (?, ?, 'OTP_SENT', ?, ?, ?, 'NEW')", userId, email, MailService.clip(ip, 45), MailService.clip(userAgent, 300), deviceId);
        return new Gate("OTP", deviceId, null, "NEW", challenge, mask(email), null);
    }

    private void sendCode(String email, String name, String code, String ip, String userAgent) {
        DeviceInfo info = DeviceInfo.parse(userAgent);
        MailService.Result r = mail.send("DEVICE_CODE", List.of(email), List.of(), "Your Suma Tracking sign-in code: " + code,
                "Hello " + name + ",\n\nYour sign-in code is: " + code + "\n\nIt works for " + OTP_MINUTES + " minutes, one time only.\n"
                        + "Device: " + info.label() + ", IP " + safe(ip) + "\n\nIf this was not you, change your password and tell your Super Admin.",
                MailService.wrap("Your sign-in code", "<p>Hello " + MailService.html(name) + ",</p>"
                        + "<p>Someone is signing in to Suma Tracking from a new device:</p>"
                        + "<p style=\"color:#5E6573\">" + MailService.html(info.label()) + " &middot; IP " + MailService.html(safe(ip)) + "</p>"
                        + "<p style=\"font:700 34px/1 monospace;letter-spacing:8px;margin:22px 0\">" + code + "</p>"
                        + "<p>It works for " + OTP_MINUTES + " minutes, one time only. Never give this code to anyone.</p>"
                        + "<p style=\"color:#5E6573\">If this was not you, change your password and tell your Super Admin.</p>"),
                null, null);
        if (!r.sent()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The code could not be emailed. Try again in a minute.");
        }
    }

    /** Checks the code. Wrong codes count; after 5 the code stops working. */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public Verified verify(String challenge, String code, String ip, String userAgent) {
        Map<String, Object> otp = findOtp(challenge);
        long otpId = ((Number) otp.get("id")).longValue();
        long userId = ((Number) otp.get("user_id")).longValue();
        String email = (String) otp.get("email");
        if (code == null || !code.matches("^\\d{6}$") || !MessageDigest.isEqual(
                codeHash(challenge, code).getBytes(StandardCharsets.US_ASCII), ((String) otp.get("code_hash")).getBytes(StandardCharsets.US_ASCII))) {
            int attempts = ((Number) otp.get("attempts")).intValue() + 1;
            jdbc.update("UPDATE security_device_otps SET attempts = ?, used_at = CASE WHEN ? >= ? THEN now() ELSE used_at END WHERE id = ?",
                    attempts, attempts, OTP_MAX_ATTEMPTS, otpId);
            jdbc.update("INSERT INTO login_history (user_id, email_attempted, event, ip_address, user_agent, device_trust) "
                    + "VALUES (?, ?, 'OTP_FAILED', ?, ?, 'NEW')", userId, email, MailService.clip(ip, 45), MailService.clip(userAgent, 300));
            int left = OTP_MAX_ATTEMPTS - attempts;
            if (left <= 0) {
                alert(userId, email, "OTP_FAILED", (String) otp.get("full_name") + " typed a wrong sign-in code " + OTP_MAX_ATTEMPTS
                        + " times from a new device.", ip, true);
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Too many wrong codes. Sign in again to get a new code.");
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Wrong code. " + left + (left == 1 ? " try" : " tries") + " left.");
        }
        jdbc.update("UPDATE security_device_otps SET used_at = now() WHERE id = ?", otpId);
        DeviceInfo info = DeviceInfo.parse(userAgent);
        String location = location(ip);
        Long deviceId = otp.get("device_id") == null ? null : ((Number) otp.get("device_id")).longValue();
        String token = null;
        if (deviceId == null) {
            token = newToken();
            deviceId = insertDevice(userId, token, info, ip, location, "TRUSTED", "OTP");
        } else {
            jdbc.update("UPDATE security_devices SET status = 'TRUSTED', trusted_by = 'OTP' WHERE id = ?", deviceId);
            touch(deviceId, ip, location, info);
        }
        jdbc.update("INSERT INTO login_history (user_id, email_attempted, event, ip_address, user_agent, device_id, device_trust, browser, "
                        + "browser_version, os, device_type, location) VALUES (?, ?, 'OTP_VERIFIED', ?, ?, ?, 'TRUSTED', ?, ?, ?, ?, ?)",
                userId, email, MailService.clip(ip, 45), MailService.clip(userAgent, 300), deviceId, info.browser(),
                info.browserVersion(), info.os(), info.deviceType(), location);
        return new Verified(userId, deviceId, token);
    }

    @Transactional
    public String resend(String challenge, String ip) {
        Map<String, Object> otp = findOtp(challenge);
        long otpId = ((Number) otp.get("id")).longValue();
        int resends = ((Number) otp.get("resends")).intValue();
        if (resends >= OTP_MAX_RESENDS) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "No more new codes for this sign-in. Sign in again.");
        }
        Instant last = ((Timestamp) otp.get("last_sent_at")).toInstant();
        long wait = OTP_RESEND_WAIT_SECONDS - Duration.between(last, Instant.now()).getSeconds();
        if (wait > 0) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Wait " + wait + " seconds before asking for a new code.");
        }
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        jdbc.update("UPDATE security_device_otps SET code_hash = ?, resends = resends + 1, last_sent_at = now(), expires_at = ? WHERE id = ?",
                codeHash(challenge, code), Timestamp.from(Instant.now().plus(Duration.ofMinutes(OTP_MINUTES))), otpId);
        sendCode((String) otp.get("email"), (String) otp.get("full_name"), code, ip, (String) otp.get("user_agent"));
        return "A new code was sent to " + mask((String) otp.get("email")) + ".";
    }

    private Map<String, Object> findOtp(String challenge) {
        if (challenge == null || !challenge.matches("^[A-Za-z0-9_-]{30,64}$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This sign-in has expired. Sign in again.");
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT o.*, u.email, u.full_name FROM security_device_otps o "
                + "JOIN users u ON u.id = o.user_id WHERE o.challenge_hash = ? AND o.used_at IS NULL AND o.expires_at > now() "
                + "AND u.status = 'ACTIVE'", sha256(challenge));
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This code has expired or was already used. Sign in again.");
        }
        return rows.get(0);
    }

    // ============================================================== details for every attempt

    /**
     * Saves one sign-in attempt WITH its device, browser, system and location, in one INSERT.
     * login_history is add-only (V5 database trigger blocks every UPDATE), so the details must go in at once.
     */
    public void logAttempt(Long userId, String email, String event, String ip, String userAgent, Instant at, Long deviceId, String trust) {
        DeviceInfo info = DeviceInfo.parse(userAgent);
        jdbc.update("INSERT INTO login_history (user_id, email_attempted, event, ip_address, user_agent, created_at, device_id, device_trust, "
                        + "browser, browser_version, os, device_type, location) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                userId, MailService.clip(email == null ? "" : email, 254), event, MailService.clip(ip, 45), MailService.clip(userAgent, 300),
                Timestamp.from(at == null ? Instant.now() : at), deviceId, trust, MailService.clip(info.browser(), 40),
                MailService.clip(info.browserVersion(), 20), MailService.clip(info.os(), 40), info.deviceType(), MailService.clip(location(ip), 120));
    }

    /** The trust of the device a failed attempt came from (for the activity table). */
    public Object[] deviceOf(Long userId, String rawToken) {
        Map<String, Object> d = findDevice(rawToken);
        if (d == null || userId == null || ((Number) d.get("user_id")).longValue() != userId) {
            return new Object[]{null, "UNKNOWN"};
        }
        return new Object[]{((Number) d.get("id")).longValue(), d.get("status")};
    }

    /** Many wrong passwords for one email or from one IP address in 15 minutes raise one alert. */
    public void failedCheck(Long userId, String email, String ip) {
        Timestamp since = Timestamp.from(Instant.now().minus(Duration.ofMinutes(15)));
        Long byEmail = jdbc.queryForObject("SELECT COUNT(*) FROM login_history WHERE email_attempted = ? AND event IN ('LOGIN_FAILED', 'LOGIN_LOCKED') "
                + "AND created_at > ?", Long.class, email, since);
        Long byIp = ip == null ? 0L : jdbc.queryForObject("SELECT COUNT(*) FROM login_history WHERE ip_address = ? "
                + "AND event IN ('LOGIN_FAILED', 'LOGIN_LOCKED') AND created_at > ?", Long.class, ip, since);
        if ((byEmail != null && byEmail >= 5) || (byIp != null && byIp >= 10)) {
            Long recent = jdbc.queryForObject("SELECT COUNT(*) FROM security_alerts WHERE kind = 'FAILED_BURST' AND created_at > now() - interval '30 minutes' "
                    + "AND (email = ? OR ip_address = ?)", Long.class, email, ip);
            if (recent == null || recent == 0) {
                alert(userId, email, "FAILED_BURST", byEmail + " wrong sign-ins for " + email + " and " + byIp + " from IP " + safe(ip)
                        + " in 15 minutes.", ip, true);
            }
        }
    }

    public void bindSession(long sessionId, Long deviceId) {
        if (deviceId != null) {
            jdbc.update("UPDATE user_sessions SET device_id = ? WHERE id = ?", deviceId, sessionId);
        }
    }

    // ============================================================== location (approximate)

    /** Where an IP address is, roughly. Private addresses are never looked up. Online lookup only when switched on. */
    public String location(String ip) {
        if (ip == null || ip.isBlank()) {
            return null;
        }
        if (ip.equals("127.0.0.1") || ip.equals("::1")) {
            return "This computer";
        }
        if (isPrivate(ip)) {
            return "Private network (office / home)";
        }
        if (!flag("security.geoLookup") || !ip.matches("^[0-9a-fA-F:.]{3,45}$")) {
            return null;
        }
        String[] cached = geoCache.get(ip);
        if (cached != null && Long.parseLong(cached[1]) > System.currentTimeMillis()) {
            return cached[0];
        }
        String place = null;
        try {
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create("https://ipwho.is/" + ip
                    + "?fields=success,city,region,country")).timeout(Duration.ofSeconds(3)).GET().build(), HttpResponse.BodyHandlers.ofString());
            String body = res.body();
            if (res.statusCode() == 200 && body.contains("\"success\":true")) {
                String city = field(body, "city");
                String region = field(body, "region");
                String country = field(body, "country");
                place = String.join(", ", java.util.stream.Stream.of(city, region, country).filter(s -> s != null && !s.isBlank()).toList());
                if (place.isBlank()) {
                    place = null;
                }
            }
        } catch (Exception e) {
            log.debug("Location lookup failed for {}: {}", ip, e.toString());
        }
        geoCache.put(ip, new String[]{place, String.valueOf(System.currentTimeMillis() + Duration.ofHours(12).toMillis())});
        if (geoCache.size() > 5000) {
            geoCache.clear();
        }
        return place == null ? null : MailService.clip(place, 120);
    }

    private static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]{0,80})\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    static boolean isPrivate(String ip) {
        String v = ip.startsWith("::ffff:") ? ip.substring(7) : ip;
        if (v.startsWith("10.") || v.startsWith("192.168.") || v.startsWith("169.254.")) {
            return true;
        }
        if (v.startsWith("172.")) {
            String[] p = v.split("\\.");
            try {
                int second = Integer.parseInt(p[1]);
                return second >= 16 && second <= 31;
            } catch (RuntimeException e) {
                return false;
            }
        }
        String lower = v.toLowerCase(Locale.ROOT);
        return lower.startsWith("fc") || lower.startsWith("fd") || lower.startsWith("fe80");
    }

    // ============================================================== helpers

    boolean flag(String key) {
        try {
            String v = settings.text(key);
            return v != null && (v.trim().equals("1") || v.trim().equalsIgnoreCase("true"));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private Map<String, Object> findDevice(String rawToken) {
        if (rawToken == null || !rawToken.matches("^[A-Za-z0-9_-]{30,64}$")) {
            return null;
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, user_id, status FROM security_devices WHERE token_hash = ?", sha256(rawToken));
        return rows.isEmpty() ? null : rows.get(0);
    }

    private long insertDevice(long userId, String token, DeviceInfo info, String ip, String location, String status, String trustedBy) {
        Long id = jdbc.queryForObject("INSERT INTO security_devices (user_id, token_hash, label, browser, os, device_type, first_ip, last_ip, "
                        + "last_location, status, trusted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id", Long.class,
                userId, sha256(token), MailService.clip(info.label(), 120), info.browser(), info.os(), info.deviceType(),
                MailService.clip(ip, 64), MailService.clip(ip, 64), location, status, trustedBy);
        return id == null ? 0 : id;
    }

    private void touch(long deviceId, String ip, String location, DeviceInfo info) {
        jdbc.update("UPDATE security_devices SET last_seen_at = now(), last_ip = ?, last_location = COALESCE(?, last_location), label = ? WHERE id = ?",
                MailService.clip(ip, 64), location, MailService.clip(info.label(), 120), deviceId);
    }

    private void newNetworkCheck(long userId, String email, String name, String ip) {
        if (ip == null || ip.equals("127.0.0.1") || ip.equals("::1")) {
            return;
        }
        Long seen = jdbc.queryForObject("SELECT COUNT(*) FROM login_history WHERE user_id = ? AND event = 'LOGIN_SUCCESS' AND ip_address = ?",
                Long.class, userId, ip);
        Long any = jdbc.queryForObject("SELECT COUNT(*) FROM login_history WHERE user_id = ? AND event = 'LOGIN_SUCCESS'", Long.class, userId);
        if (seen != null && seen == 0 && any != null && any > 0) {
            String where = location(ip);
            alert(userId, email, "NEW_NETWORK", name + " signed in from a new network: IP " + ip + (where == null ? "" : " (" + where + ")") + ".", ip, false);
        }
    }

    void alert(Long userId, String email, String kind, String detail, String ip, boolean tellAdmins) {
        jdbc.update("INSERT INTO security_alerts (user_id, email, kind, detail, ip_address) VALUES (?, ?, ?, ?, ?)",
                userId, MailService.clip(email, 254), kind, MailService.clip(detail, 300), MailService.clip(ip, 64));
        if (tellAdmins) {
            try {
                notifications.send(notifications.superAdmins(), "SECURITY", "Security alert: " + kind.replace('_', ' ').toLowerCase(Locale.ROOT),
                        MailService.clip(detail, 300) + " Open Login & Device Security to check.", null, null);
            } catch (RuntimeException e) {
                log.warn("Could not send the security alert", e);
            }
        }
    }

    static String newToken() {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The code is saved only as a fingerprint mixed with its own sign-in, so the same code never looks the same twice. */
    static String codeHash(String challenge, String code) {
        return sha256("suma-otp:" + challenge + ":" + code);
    }

    static String mask(String email) {
        int at = email == null ? -1 : email.indexOf('@');
        if (at < 1) {
            return "";
        }
        String n = email.substring(0, at);
        return (n.length() <= 2 ? n.substring(0, 1) : n.substring(0, 2)) + "*****" + email.substring(at);
    }

    private static String safe(String ip) {
        return ip == null ? "unknown" : ip;
    }
}

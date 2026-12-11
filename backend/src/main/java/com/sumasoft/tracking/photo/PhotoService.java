package com.sumasoft.tracking.photo;

import com.sumasoft.tracking.audit.AuditService;
import com.sumasoft.tracking.auth.AccessService;
import com.sumasoft.tracking.auth.AuthenticatedUser;
import com.sumasoft.tracking.rbac.RbacService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Step 50: profile photos. Every user can put their own photo in Settings; HR (Employee Lifecycle) can put one for an employee.
 * The browser makes a small square JPEG (at most 400 KB) before sending it. Photos are shown to signed-in users only.
 */
@Service
public class PhotoService {

    private static final int MAX = 409_600;

    private final AccessService access;
    private final RbacService rbac;
    private final AuditService audit;
    private final JdbcTemplate jdbc;

    public PhotoService(AccessService access, RbacService rbac, AuditService audit, DataSource dataSource) {
        this.access = access;
        this.rbac = rbac;
        this.audit = audit;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    public record PhotoForm(String dataUrl) {
    }

    @Transactional(readOnly = true)
    public Map<String, Object> get(long userId) {
        access.current();
        List<Map<String, Object>> r = jdbc.queryForList("SELECT content_type, data, updated_at FROM user_photos WHERE user_id = ?", userId);
        if (r.isEmpty()) {
            return Map.of("userId", userId);
        }
        String type = (String) r.get(0).get("content_type");
        byte[] data = (byte[]) r.get(0).get("data");
        return Map.of("userId", userId, "dataUrl", "data:" + type + ";base64," + Base64.getEncoder().encodeToString(data),
                "updatedAt", ((java.sql.Timestamp) r.get(0).get("updated_at")).toInstant().toString());
    }

    @Transactional
    public Map<String, Object> save(Long forUser, PhotoForm f) {
        AuthenticatedUser me = access.current();
        long target = forUser == null ? me.userId() : forUser;
        if (target != me.userId() && !access.isSuperAdmin(me) && !rbac.has(me, "EMPLOYEE_LIFECYCLE")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You can change only your own photo");
        }
        String url = f == null || f.dataUrl() == null ? "" : f.dataUrl().trim();
        String type;
        if (url.startsWith("data:image/jpeg;base64,")) {
            type = "image/jpeg";
        } else if (url.startsWith("data:image/png;base64,")) {
            type = "image/png";
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a JPG or PNG photo");
        }
        byte[] data;
        try {
            data = Base64.getDecoder().decode(url.substring(url.indexOf(',') + 1));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The photo could not be read");
        }
        if (data.length < 100 || data.length > MAX) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The photo must be smaller than 400 KB");
        }
        boolean jpg = (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8;
        boolean png = (data[0] & 0xFF) == 0x89 && data[1] == 'P';
        if (!(jpg && type.equals("image/jpeg")) && !(png && type.equals("image/png"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This is not a real JPG or PNG photo");
        }
        Long exists = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Long.class, target);
        if (exists == null || exists == 0) {
            throw AccessService.notFound("Employee not found");
        }
        jdbc.update("INSERT INTO user_photos (user_id, content_type, data) VALUES (?, ?, ?) ON CONFLICT (user_id) DO UPDATE SET "
                + "content_type = EXCLUDED.content_type, data = EXCLUDED.data, updated_at = now()", target, type, data);
        audit.record("PROFILE_PHOTO_CHANGED", "USER", target, null, null, null, Map.of("bytes", data.length));
        return get(target);
    }

    /** The owner removes their own photo (this one is really deleted: it is personal). */
    @Transactional
    public Map<String, Object> remove(Long forUser) {
        AuthenticatedUser me = access.current();
        long target = forUser == null ? me.userId() : forUser;
        if (target != me.userId() && !access.isSuperAdmin(me) && !rbac.has(me, "EMPLOYEE_LIFECYCLE")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You can remove only your own photo");
        }
        jdbc.update("DELETE FROM user_photos WHERE user_id = ?", target);
        audit.record("PROFILE_PHOTO_REMOVED", "USER", target, null, null, null, Map.of("removed", true));
        return Map.of("userId", target);
    }
}

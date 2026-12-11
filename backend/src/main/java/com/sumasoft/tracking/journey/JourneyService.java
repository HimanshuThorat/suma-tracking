package com.sumasoft.tracking.journey;

import com.sumasoft.tracking.audit.AuditService;
import com.sumasoft.tracking.auth.AccessService;
import com.sumasoft.tracking.auth.AuthenticatedUser;
import com.sumasoft.tracking.common.JsonSafe;
import com.sumasoft.tracking.rbac.RbacService;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Step 48: People Journey - onboarding, offboarding and the full record of every employee, kept for ever.
 * Who: the Super Admin, and roles given EMPLOYEE_JOURNEY in the Permission matrix. Salary history: Super Admin only.
 *
 * Where to change things later:
 *  - the onboarding / offboarding checklist items: JourneyPage.jsx (ONBOARD and OFFBOARD lists); they are saved as JSON here
 *  - what "Complete exit" does: completeExit()
 */
@Service
public class JourneyService {

    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    static final String PERMISSION = "EMPLOYEE_JOURNEY";

    private final AccessService access;
    private final RbacService rbac;
    private final AuditService audit;
    private final JdbcTemplate jdbc;

    public JourneyService(AccessService access, RbacService rbac, AuditService audit, DataSource dataSource) {
        this.access = access;
        this.rbac = rbac;
        this.audit = audit;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    public record ProfileForm(String joinedOn, String employmentType, String probationEnd, String onboarding, String onboardingNote) {
    }

    public record NoticeForm(String resignedOn, String lastWorkingDay, String exitType, String exitReason) {
    }

    public record OffboardForm(String offboarding, String rehire, String exitReason, String lastWorkingDay) {
    }

    public record EventForm(String date, String kind, String title, String detail) {
    }

    public record RejoinForm(String joinedOn) {
    }

    private AuthenticatedUser allowed() {
        AuthenticatedUser me = access.current();
        if (!access.isSuperAdmin(me) && !rbac.has(me, PERMISSION)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Super Admin (or HR with People Journey access) can open this");
        }
        return me;
    }

    private void ensureRows() {
        jdbc.update("INSERT INTO employee_journey (user_id, joined_on, exit_status) SELECT u.id, (u.created_at AT TIME ZONE 'Asia/Kolkata')::date, "
                + "CASE WHEN u.status = 'INACTIVE' THEN 'LEFT' ELSE 'NONE' END FROM users u WHERE NOT EXISTS (SELECT 1 FROM employee_journey j WHERE j.user_id = u.id)");
    }

    // ================================================================== list and summary

    @Transactional
    public Map<String, Object> list(String q, String filter) {
        allowed();
        ensureRows();
        LocalDate today = LocalDate.now(ZONE);
        StringBuilder sql = new StringBuilder("SELECT u.id, u.full_name, u.employee_code, u.email, u.designation, u.department, u.status, r.name AS role_name, "
                + "j.joined_on, j.employment_type, j.exit_status, j.last_working_day, j.resigned_on, j.exit_type, j.onboarding, "
                + "(SELECT COUNT(*) FROM project_assignments pa WHERE pa.user_id = u.id AND pa.active) AS projects_now, "
                + "(SELECT COUNT(DISTINCT ap.project_id) FROM assignment_periods ap WHERE ap.user_id = u.id) AS projects_ever "
                + "FROM users u JOIN roles r ON r.id = u.role_id JOIN employee_journey j ON j.user_id = u.id WHERE TRUE");
        List<Object> args = new ArrayList<>();
        String f = filter == null ? "ALL" : filter.toUpperCase(Locale.ROOT);
        switch (f) {
            case "ACTIVE" -> sql.append(" AND u.status = 'ACTIVE' AND j.exit_status = 'NONE'");
            case "NOTICE" -> sql.append(" AND j.exit_status = 'NOTICE'");
            case "LEFT" -> sql.append(" AND (j.exit_status = 'LEFT' OR u.status = 'INACTIVE')");
            case "NEW" -> sql.append(" AND j.joined_on >= CURRENT_DATE - 90");
            default -> { }
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase(Locale.ROOT).replace("%", "").replace("_", "") + "%";
            sql.append(" AND (lower(u.full_name) LIKE ? OR lower(u.employee_code) LIKE ? OR lower(u.email) LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" ORDER BY lower(u.full_name) LIMIT 1000");
        List<Map<String, Object>> rows = jdbc.query(sql.toString(), (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("userId", rs.getLong("id"));
            m.put("name", rs.getString("full_name"));
            m.put("code", rs.getString("employee_code"));
            m.put("email", rs.getString("email"));
            m.put("designation", rs.getString("designation"));
            m.put("department", rs.getString("department"));
            m.put("role", rs.getString("role_name"));
            m.put("accountStatus", rs.getString("status"));
            LocalDate joined = rs.getDate("joined_on") == null ? null : rs.getDate("joined_on").toLocalDate();
            LocalDate lwd = rs.getDate("last_working_day") == null ? null : rs.getDate("last_working_day").toLocalDate();
            m.put("joinedOn", joined == null ? null : joined.toString());
            m.put("employmentType", rs.getString("employment_type"));
            m.put("exitStatus", rs.getString("exit_status"));
            m.put("lastWorkingDay", lwd == null ? null : lwd.toString());
            m.put("exitType", rs.getString("exit_type"));
            LocalDate end = "LEFT".equals(rs.getString("exit_status")) && lwd != null ? lwd : today;
            m.put("tenureMonths", joined == null ? null : Math.max(0, ChronoUnit.MONTHS.between(joined, end)));
            m.put("projectsNow", rs.getLong("projects_now"));
            m.put("projectsEver", rs.getLong("projects_ever"));
            m.put("onboarding", rs.getString("onboarding"));
            return m;
        }, args.toArray());

        Map<String, Object> s = new LinkedHashMap<>();
        s.put("active", count("SELECT COUNT(*) FROM users u JOIN employee_journey j ON j.user_id = u.id WHERE u.status = 'ACTIVE' AND j.exit_status <> 'LEFT'"));
        s.put("joinedThisYear", count("SELECT COUNT(*) FROM employee_journey WHERE joined_on >= date_trunc('year', CURRENT_DATE)"));
        s.put("joined90", count("SELECT COUNT(*) FROM employee_journey WHERE joined_on >= CURRENT_DATE - 90"));
        s.put("onNotice", count("SELECT COUNT(*) FROM employee_journey WHERE exit_status = 'NOTICE'"));
        long left12 = count("SELECT COUNT(*) FROM employee_journey WHERE exit_status = 'LEFT' AND last_working_day >= CURRENT_DATE - 365");
        s.put("left12m", left12);
        long active = (Long) s.get("active");
        s.put("attritionPct", active + left12 == 0 ? 0 : Math.round(left12 * 1000.0 / (active + left12 / 2.0)) / 10.0);
        Double avg = jdbc.queryForObject("SELECT AVG((COALESCE(CASE WHEN exit_status = 'LEFT' THEN last_working_day END, CURRENT_DATE) - joined_on) / 30.44) "
                + "FROM employee_journey WHERE joined_on IS NOT NULL", Double.class);
        s.put("avgTenureMonths", avg == null ? 0 : Math.round(avg * 10) / 10.0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", s);
        out.put("people", rows);
        out.put("canSeeSalary", access.isSuperAdmin(access.current()));
        return out;
    }

    // ================================================================== one person

    @Transactional
    public Map<String, Object> person(long userId) {
        AuthenticatedUser me = allowed();
        ensureRows();
        List<Map<String, Object>> u = jdbc.queryForList("SELECT u.id, u.full_name, u.employee_code, u.email, u.contact_number, u.designation, u.department, "
                + "u.skill_set, u.status, u.shift_start, u.shift_end, u.weekly_off, u.created_at, r.name AS role_name, m.full_name AS manager "
                + "FROM users u JOIN roles r ON r.id = u.role_id LEFT JOIN users m ON m.id = u.reporting_manager_id WHERE u.id = ?", userId);
        if (u.isEmpty()) {
            throw AccessService.notFound("Employee not found");
        }
        Map<String, Object> j = jdbc.queryForList("SELECT j.*, x.full_name AS updated_by FROM employee_journey j LEFT JOIN users x ON x.id = j.updated_by_user_id "
                + "WHERE j.user_id = ?", userId).get(0);
        LocalDate today = LocalDate.now(ZONE);

        List<Map<String, Object>> projects = jdbc.query("SELECT ap.*, p.project_name, c.client_name FROM assignment_periods ap JOIN projects p ON p.id = ap.project_id "
                + "JOIN clients c ON c.id = p.client_id WHERE ap.user_id = ? ORDER BY ap.started_on", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            LocalDate s = rs.getDate("started_on").toLocalDate();
            LocalDate e = rs.getDate("ended_on") == null ? null : rs.getDate("ended_on").toLocalDate();
            m.put("projectId", rs.getLong("project_id"));
            m.put("project", rs.getString("project_name"));
            m.put("client", rs.getString("client_name"));
            m.put("role", rs.getString("project_role"));
            m.put("from", s.toString());
            m.put("to", e == null ? null : e.toString());
            long days = ChronoUnit.DAYS.between(s, e == null ? today : e) + 1;
            m.put("days", days);
            m.put("months", Math.round(days / 30.44 * 10) / 10.0);
            m.put("current", e == null);
            return m;
        }, userId);

        Map<String, Object> att = jdbc.queryForMap("SELECT COUNT(*) AS days, COALESCE(SUM(worked_minutes), 0) AS minutes, MIN(work_date) AS first_day, "
                + "MAX(work_date) AS last_day, COUNT(*) FILTER (WHERE marked) AS marked FROM attendance_days WHERE user_id = ?", userId);
        Map<String, Object> ros = jdbc.queryForMap("SELECT COUNT(*) FILTER (WHERE t.kind = 'WORK') AS shifts, "
                + "COUNT(*) FILTER (WHERE t.kind = 'LEAVE') AS leave, COUNT(*) FILTER (WHERE e.published_code = 'UPL') AS upl "
                + "FROM roster_entries e JOIN rosters r ON r.id = e.roster_id JOIN roster_shift_types t ON t.code = e.published_code "
                + "WHERE e.user_id = ? AND r.version > 0", userId);
        Map<String, Object> tickets = jdbc.queryForMap("SELECT COUNT(*) AS assigned, COUNT(*) FILTER (WHERE closed_by_user_id = ?) AS closed "
                + "FROM tickets WHERE assignee_user_id = ? OR closed_by_user_id = ?", userId, userId, userId);
        List<Map<String, Object>> events = jdbc.queryForList("SELECT e.id, e.event_date AS \"date\", e.kind, e.title, e.detail, x.full_name AS \"by\" "
                + "FROM journey_events e LEFT JOIN users x ON x.id = e.created_by_user_id WHERE e.user_id = ? ORDER BY e.event_date DESC, e.id DESC", userId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("user", JsonSafe.row(u.get(0)));
        out.put("journey", JsonSafe.row(j));
        out.put("projects", projects);
        out.put("attendance", JsonSafe.row(att));
        out.put("roster", JsonSafe.row(ros));
        out.put("tickets", JsonSafe.row(tickets));
        out.put("events", JsonSafe.rows(events));
        if (access.isSuperAdmin(me)) {
            out.put("salary", JsonSafe.rows(jdbc.queryForList("SELECT effective_from AS \"from\", monthly_ctc AS \"monthlyCtc\", extra_monthly AS \"extra\", note "
                    + "FROM pcm_employee_costs WHERE user_id = ? ORDER BY effective_from DESC", userId)));
            out.put("offers", JsonSafe.rows(jdbc.queryForList("SELECT id, candidate_name AS \"name\", annual_ctc AS \"annualCtc\", monthly_in_hand AS \"inHand\", status, "
                    + "joining_date AS \"joiningDate\", created_at AS \"at\" FROM pcm_offers WHERE user_id = ? ORDER BY created_at DESC", userId)));
        }
        return out;
    }

    @Transactional
    public Map<String, Object> saveProfile(long userId, ProfileForm f) {
        AuthenticatedUser me = allowed();
        ensureRows();
        exists(userId);
        LocalDate joined = date(f.joinedOn(), "Joining date", true);
        String type = f.employmentType() == null ? "FULL_TIME" : f.employmentType().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("FULL_TIME", "CONTRACT", "INTERN", "CONSULTANT").contains(type)) {
            throw bad("Choose the type of employment");
        }
        LocalDate prob = date(f.probationEnd(), "Probation end", false);
        if (prob != null && prob.isBefore(joined)) {
            throw bad("Probation cannot end before joining");
        }
        LocalDate before = jdbc.queryForObject("SELECT joined_on FROM employee_journey WHERE user_id = ?", LocalDate.class, userId);
        jdbc.update("UPDATE employee_journey SET joined_on = ?, employment_type = ?, probation_end = ?, onboarding = ?, onboarding_note = ?, "
                        + "updated_at = now(), updated_by_user_id = ? WHERE user_id = ?", Date.valueOf(joined), type, prob == null ? null : Date.valueOf(prob),
                json(f.onboarding()), clean(f.onboardingNote(), 1000), me.userId(), userId);
        if (before == null || !before.equals(joined)) {
            int moved = jdbc.update("UPDATE journey_events SET event_date = ?, detail = ? WHERE user_id = ? AND kind = 'JOINED'",
                    Date.valueOf(joined), typeLabel(type), userId);
            if (moved == 0) {
                event(userId, joined, "JOINED", "Joined Suma Soft", typeLabel(type), me.userId());
            }
        }
        audit.record("JOURNEY_PROFILE_SAVED", "USER", userId, null, null, null, Map.of("joinedOn", joined.toString(), "type", type));
        return person(userId);
    }

    @Transactional
    public Map<String, Object> startExit(long userId, NoticeForm f) {
        AuthenticatedUser me = allowed();
        exists(userId);
        LocalDate resigned = date(f.resignedOn(), "Resignation date", true);
        LocalDate lwd = date(f.lastWorkingDay(), "Last working day", true);
        if (lwd.isBefore(resigned)) {
            throw bad("The last working day cannot be before the resignation date");
        }
        String type = exitType(f.exitType());
        jdbc.update("UPDATE employee_journey SET exit_status = 'NOTICE', resigned_on = ?, last_working_day = ?, exit_type = ?, exit_reason = ?, "
                        + "updated_at = now(), updated_by_user_id = ? WHERE user_id = ?", Date.valueOf(resigned), Date.valueOf(lwd), type,
                clean(f.exitReason(), 1000), me.userId(), userId);
        event(userId, resigned, "NOTICE", "Exit started: " + exitLabel(type), "Last working day " + lwd, me.userId());
        audit.record("JOURNEY_EXIT_STARTED", "USER", userId, null, null, null, Map.of("lastWorkingDay", lwd.toString(), "type", type));
        return person(userId);
    }

    @Transactional
    public Map<String, Object> saveOffboarding(long userId, OffboardForm f) {
        AuthenticatedUser me = allowed();
        exists(userId);
        String rehire = f.rehire() == null || f.rehire().isBlank() ? null : f.rehire().trim().toUpperCase(Locale.ROOT);
        if (rehire != null && !Set.of("YES", "NO", "MAYBE").contains(rehire)) {
            throw bad("Rehire must be Yes, No or Maybe");
        }
        LocalDate lwd = date(f.lastWorkingDay(), "Last working day", false);
        jdbc.update("UPDATE employee_journey SET offboarding = ?, rehire = ?, exit_reason = COALESCE(?, exit_reason), "
                        + "last_working_day = COALESCE(?, last_working_day), updated_at = now(), updated_by_user_id = ? WHERE user_id = ?",
                json(f.offboarding()), rehire, clean(f.exitReason(), 1000), lwd == null ? null : Date.valueOf(lwd), me.userId(), userId);
        return person(userId);
    }

    /** The person has left: account off, sessions ended, removed from project teams. The record stays for ever. */
    @Transactional
    public Map<String, Object> completeExit(long userId) {
        AuthenticatedUser me = allowed();
        exists(userId);
        if (me.userId() == userId) {
            throw bad("You cannot complete your own exit");
        }
        Map<String, Object> j = jdbc.queryForMap("SELECT exit_status, last_working_day, exit_type FROM employee_journey WHERE user_id = ?", userId);
        if (!"NOTICE".equals(j.get("exit_status"))) {
            throw bad("Start the exit first (resignation date and last working day)");
        }
        LocalDate lwd = j.get("last_working_day") == null ? LocalDate.now(ZONE) : ((Date) j.get("last_working_day")).toLocalDate();
        jdbc.update("UPDATE employee_journey SET exit_status = 'LEFT', updated_at = now(), updated_by_user_id = ? WHERE user_id = ?", me.userId(), userId);
        jdbc.update("UPDATE users SET status = 'INACTIVE', updated_at = now(), version = version + 1 WHERE id = ?", userId);
        int sessions = jdbc.update("UPDATE user_sessions SET revoked_at = now() WHERE user_id = ? AND revoked_at IS NULL", userId);
        int teams = jdbc.update("UPDATE project_assignments SET active = FALSE, updated_at = now(), version = version + 1 WHERE user_id = ? AND active", userId);
        event(userId, lwd, "LEFT", "Left Suma Soft", exitLabel((String) j.get("exit_type")) + ". Removed from " + teams + (teams == 1 ? " project" : " projects")
                + ", account switched off.", me.userId());
        audit.record("JOURNEY_EXIT_COMPLETED", "USER", userId, null, null, null, Map.of("lastWorkingDay", lwd.toString(), "sessionsEnded", sessions,
                "projectsLeft", teams));
        return person(userId);
    }

    @Transactional
    public Map<String, Object> cancelExit(long userId) {
        AuthenticatedUser me = allowed();
        exists(userId);
        jdbc.update("UPDATE employee_journey SET exit_status = 'NONE', resigned_on = NULL, last_working_day = NULL, exit_type = NULL, "
                + "updated_at = now(), updated_by_user_id = ? WHERE user_id = ? AND exit_status = 'NOTICE'", me.userId(), userId);
        event(userId, LocalDate.now(ZONE), "NOTE", "Exit cancelled", "The person is staying", me.userId());
        return person(userId);
    }

    @Transactional
    public Map<String, Object> rejoin(long userId, RejoinForm f) {
        AuthenticatedUser me = allowed();
        exists(userId);
        LocalDate d = date(f == null ? null : f.joinedOn(), "Rejoining date", true);
        jdbc.update("UPDATE employee_journey SET exit_status = 'NONE', resigned_on = NULL, last_working_day = NULL, exit_type = NULL, exit_reason = NULL, "
                + "offboarding = '{}', updated_at = now(), updated_by_user_id = ? WHERE user_id = ?", me.userId(), userId);
        jdbc.update("UPDATE users SET status = 'ACTIVE', updated_at = now(), version = version + 1 WHERE id = ?", userId);
        event(userId, d, "REJOINED", "Rejoined Suma Soft", null, me.userId());
        audit.record("JOURNEY_REJOINED", "USER", userId, null, null, null, Map.of("date", d.toString()));
        return person(userId);
    }

    @Transactional
    public Map<String, Object> addEvent(long userId, EventForm f) {
        AuthenticatedUser me = allowed();
        exists(userId);
        String kind = f.kind() == null ? "NOTE" : f.kind().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("CONFIRMED", "ROLE_CHANGE", "SALARY", "PROJECT", "NOTE").contains(kind)) {
            throw bad("Choose what happened");
        }
        String title = clean(f.title(), 200);
        if (title == null) {
            throw bad("Write a short title");
        }
        if ("SALARY".equals(kind) && !access.isSuperAdmin(me)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Super Admin can add salary events");
        }
        event(userId, date(f.date(), "Date", true), kind, title, clean(f.detail(), 1000), me.userId());
        return person(userId);
    }

    // ================================================================== Excel downloads

    @Transactional(readOnly = true)
    public byte[] exportAll() {
        allowed();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT u.employee_code, u.full_name, u.email, u.designation, u.department, r.name AS role, "
                + "u.status, j.joined_on, j.employment_type, j.exit_status, j.resigned_on, j.last_working_day, j.exit_type, j.exit_reason, j.rehire, "
                + "(SELECT string_agg(p.project_name || ' (' || to_char(ap.started_on, 'Mon YYYY') || ' - ' || COALESCE(to_char(ap.ended_on, 'Mon YYYY'), 'now') "
                + "|| ')', '; ' ORDER BY ap.started_on) FROM assignment_periods ap JOIN projects p ON p.id = ap.project_id WHERE ap.user_id = u.id) AS projects "
                + "FROM users u JOIN roles r ON r.id = u.role_id LEFT JOIN employee_journey j ON j.user_id = u.id ORDER BY lower(u.full_name)");
        String[] head = {"Employee ID", "Name", "Email", "Designation", "Department", "Role", "Account", "Joined on", "Type", "Exit status",
                "Resigned on", "Last working day", "Exit type", "Exit reason", "Rehire", "Projects (from - to)"};
        String[] keys = {"employee_code", "full_name", "email", "designation", "department", "role", "status", "joined_on", "employment_type",
                "exit_status", "resigned_on", "last_working_day", "exit_type", "exit_reason", "rehire", "projects"};
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("People Journey");
            header(wb, sh, head);
            int r = 1;
            for (Map<String, Object> m : rows) {
                Row row = sh.createRow(r++);
                for (int c = 0; c < keys.length; c++) {
                    Object v = m.get(keys[c]);
                    row.createCell(c).setCellValue(v == null ? "" : v.toString());
                }
            }
            for (int c = 0; c < head.length; c++) {
                sh.setColumnWidth(c, c == 15 ? 18000 : 5000);
            }
            wb.write(out);
            audit.record("JOURNEY_EXPORTED", "USER", null, null, null, null, Map.of("rows", rows.size()));
            return out.toByteArray();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not make the Excel file");
        }
    }

    private static void header(XSSFWorkbook wb, Sheet sh, String[] head) {
        CellStyle st = wb.createCellStyle();
        Font f = wb.createFont();
        f.setBold(true);
        st.setFont(f);
        Row h = sh.createRow(0);
        for (int c = 0; c < head.length; c++) {
            h.createCell(c).setCellValue(head[c]);
            h.getCell(c).setCellStyle(st);
        }
        sh.createFreezePane(0, 1);
    }

    // ================================================================== helpers

    private void event(long userId, LocalDate d, String kind, String title, String detail, long by) {
        jdbc.update("INSERT INTO journey_events (user_id, event_date, kind, title, detail, created_by_user_id) VALUES (?, ?, ?, ?, ?, ?)",
                userId, Date.valueOf(d), kind, title, detail, by);
    }

    private void exists(long userId) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Long.class, userId);
        if (n == null || n == 0) {
            throw AccessService.notFound("Employee not found");
        }
        ensureRows();
    }

    private long count(String sql) {
        Long n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0 : n;
    }

    private static String exitType(String v) {
        String t = v == null ? "RESIGNED" : v.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("RESIGNED", "TERMINATED", "CONTRACT_END", "ABSCONDED", "RETIRED", "OTHER").contains(t)) {
            throw bad("Choose the type of exit");
        }
        return t;
    }

    private static String exitLabel(String t) {
        return switch (t == null ? "" : t) {
            case "RESIGNED" -> "Resigned";
            case "TERMINATED" -> "Terminated";
            case "CONTRACT_END" -> "Contract ended";
            case "ABSCONDED" -> "Absconded";
            case "RETIRED" -> "Retired";
            default -> "Exit";
        };
    }

    private static String typeLabel(String t) {
        return switch (t) {
            case "CONTRACT" -> "Contract";
            case "INTERN" -> "Intern";
            case "CONSULTANT" -> "Consultant";
            default -> "Full time";
        };
    }

    /** Checklists are small JSON objects made by the page, for example {"laptop":true,"email":false}. */
    private static String json(String v) {
        if (v == null || v.isBlank()) {
            return "{}";
        }
        String s = v.trim();
        if (!s.startsWith("{") || !s.endsWith("}") || s.length() > 4000) {
            throw bad("The checklist could not be saved");
        }
        return s;
    }

    private static LocalDate date(String v, String label, boolean required) {
        if (v == null || v.isBlank()) {
            if (required) {
                throw bad("Choose the " + label.toLowerCase(Locale.ROOT));
            }
            return null;
        }
        try {
            LocalDate d = LocalDate.parse(v.trim().substring(0, Math.min(10, v.trim().length())));
            if (d.getYear() < 1980 || d.getYear() > 2100) {
                throw bad(label + " is out of range");
            }
            return d;
        } catch (DateTimeParseException e) {
            throw bad(label + " must look like 2026-12-31");
        }
    }

    private static String clean(String v, int max) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String s = v.strip();
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }
}

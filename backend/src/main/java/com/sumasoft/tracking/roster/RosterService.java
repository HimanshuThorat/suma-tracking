package com.sumasoft.tracking.roster;

import com.sumasoft.tracking.audit.AuditService;
import com.sumasoft.tracking.auth.AccessService;
import com.sumasoft.tracking.auth.AuthenticatedUser;
import com.sumasoft.tracking.common.JsonSafe;
import com.sumasoft.tracking.notification.NotificationService;
import com.sumasoft.tracking.rbac.RbacService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Step 48: the shift roster.
 * A Project Lead (Project Manager or Team Leader of the project, with ROSTER_MANAGE) fills the month, then publishes it.
 * The team sees only the published copy (published_code). Each team member can say "I have seen it".
 *
 * Where to change things later:
 *  - shift codes and colours: the Shift types list on the Roster page (table roster_shift_types)
 *  - who is a Project Lead: canManage() below
 *  - what counts as a night shift / late: weekResults() below
 */
@Service
public class RosterService {

    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    static final String MANAGE = "ROSTER_MANAGE";
    static final int LATE_MINUTES = 15;

    private final AccessService access;
    private final RbacService rbac;
    private final AuditService audit;
    private final NotificationService notifications;
    private final JdbcTemplate jdbc;

    public RosterService(AccessService access, RbacService rbac, AuditService audit, NotificationService notifications, DataSource dataSource) {
        this.access = access;
        this.rbac = rbac;
        this.audit = audit;
        this.notifications = notifications;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    // ================================================================== records

    public record ProjectItem(long projectId, String project, String client, boolean canManage, String myRole) {
    }

    public record ShiftType(String code, String label, String kind, String start, String end, String color, boolean night, int sortOrder) {
    }

    public record ShiftTypeForm(String label, String kind, String start, String end, String color) {
    }

    public record Cell(String draft, String published, String note) {
    }

    public record Person(long userId, String name, String code, String projectRole, boolean onTeam, Integer ackedVersion,
                         Map<String, Cell> cells) {
    }

    public record RosterView(long projectId, String project, String client, String month, Long rosterId, String status, int version,
                             Instant publishedAt, String publishedBy, String note, boolean canManage, int pendingChanges,
                             List<String> days, List<Person> people) {
    }

    public record CellChange(Long userId, String date, String code) {
    }

    public record CellsForm(List<CellChange> cells) {
    }

    public record PublishForm(String note) {
    }

    public record MyShift(String date, String code, long projectId, String project) {
    }

    public record MyRoster(String month, List<MyShift> shifts, List<Map<String, Object>> rosters) {
    }

    public record PersonWeek(long userId, String name, String code, int workShifts, int nightShifts, int ot, int off, int leave,
                             int upl, int absent, int punchedDays, int missedShifts, int lateDays, long workedMinutes) {
    }

    public record WeekResult(long projectId, String from, String to, List<PersonWeek> people) {
    }

    // ================================================================== access

    public AuthenticatedUser me() {
        return access.current();
    }

    /** Super Admin, or a Project Manager / Team Leader of this project who has ROSTER_MANAGE. */
    public boolean canManage(AuthenticatedUser me, long projectId) {
        if (access.isSuperAdmin(me)) {
            return true;
        }
        if (!rbac.has(me, MANAGE)) {
            return false;
        }
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM project_assignments WHERE project_id = ? AND user_id = ? AND active "
                + "AND project_role IN ('PROJECT_MANAGER', 'TEAM_LEADER')", Long.class, projectId, me.userId());
        return n != null && n > 0;
    }

    public boolean canView(AuthenticatedUser me, long projectId) {
        if (canManage(me, projectId) || access.seesEverything(me)) {
            return true;
        }
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM project_assignments WHERE project_id = ? AND user_id = ? AND active",
                Long.class, projectId, me.userId());
        return n != null && n > 0;
    }

    public void requireManage(AuthenticatedUser me, long projectId) {
        if (!canManage(me, projectId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the Project Manager or Team Leader of this project can change its roster");
        }
    }

    @Transactional(readOnly = true)
    public List<ProjectItem> projects() {
        AuthenticatedUser me = me();
        boolean all = access.isSuperAdmin(me) || access.seesEverything(me);
        String sql = "SELECT p.id, p.project_name, c.client_name, pa.project_role FROM projects p JOIN clients c ON c.id = p.client_id "
                + "LEFT JOIN project_assignments pa ON pa.project_id = p.id AND pa.user_id = ? AND pa.active "
                + "WHERE p.status = 'ACTIVE' " + (all ? "" : "AND pa.id IS NOT NULL ") + "ORDER BY lower(c.client_name), lower(p.project_name)";
        return jdbc.query(sql, (rs, i) -> new ProjectItem(rs.getLong("id"), rs.getString("project_name"), rs.getString("client_name"),
                canManage(me, rs.getLong("id")), rs.getString("project_role")), me.userId());
    }

    // ================================================================== shift types

    @Transactional(readOnly = true)
    public List<ShiftType> shiftTypes() {
        me();
        return jdbc.query("SELECT * FROM roster_shift_types WHERE active ORDER BY sort_order, code", (rs, i) -> {
            LocalTime s = rs.getTime("start_time") == null ? null : rs.getTime("start_time").toLocalTime();
            LocalTime e = rs.getTime("end_time") == null ? null : rs.getTime("end_time").toLocalTime();
            return new ShiftType(rs.getString("code"), rs.getString("label"), rs.getString("kind"), s == null ? null : s.toString(),
                    e == null ? null : e.toString(), rs.getString("color"), isNight(s, e), rs.getInt("sort_order"));
        });
    }

    /** Adds a shift type, for example 07:00 - 16:00. Any Project Lead may add one. */
    @Transactional
    public List<ShiftType> addShiftType(ShiftTypeForm form) {
        AuthenticatedUser me = me();
        if (!access.isSuperAdmin(me) && !rbac.has(me, MANAGE)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only Project Leads can add shift types");
        }
        String kind = form == null || form.kind() == null ? "WORK" : form.kind().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("WORK", "OFF", "LEAVE", "ABSENT").contains(kind)) {
            throw bad("Choose the kind: WORK, OFF, LEAVE or ABSENT");
        }
        String label = clean(form.label(), 60);
        String code;
        LocalTime s = null;
        LocalTime e = null;
        if (kind.equals("WORK")) {
            s = time(form.start(), "Start time");
            e = time(form.end(), "End time");
            if (s.equals(e)) {
                throw bad("Start and end cannot be the same");
            }
            code = s + "-" + e;
            if (label == null) {
                label = (isNight(s, e) ? "Night " : "Shift ") + s + " - " + e;
            }
        } else {
            if (label == null) {
                throw bad("Type a name, for example Comp off");
            }
            code = label.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9 _/-]", "").trim();
            code = code.length() > 20 ? code.substring(0, 20).trim() : code;
            if (code.isEmpty()) {
                throw bad("Use letters or numbers in the name");
            }
        }
        String color = form.color() != null && form.color().matches("^#[0-9A-Fa-f]{6}$") ? form.color() : "#64748B";
        Long exists = jdbc.queryForObject("SELECT COUNT(*) FROM roster_shift_types WHERE code = ?", Long.class, code);
        if (exists != null && exists > 0) {
            jdbc.update("UPDATE roster_shift_types SET active = TRUE, label = ?, color = ? WHERE code = ?", label, color, code);
        } else {
            jdbc.update("INSERT INTO roster_shift_types (code, label, kind, start_time, end_time, color, sort_order) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    code, label, kind, s == null ? null : java.sql.Time.valueOf(s), e == null ? null : java.sql.Time.valueOf(e), color,
                    kind.equals("WORK") ? 75 : 95);
        }
        audit.record("ROSTER_SHIFT_TYPE_SAVED", "SYSTEM_SETTINGS", null, null, null, null, Map.of("code", code, "kind", kind));
        return shiftTypes();
    }

    /** Makes sure a work shift like 07:00-16:00 exists (used by the Excel import). */
    public String ensureWorkType(LocalTime s, LocalTime e) {
        String code = s + "-" + e;
        jdbc.update("INSERT INTO roster_shift_types (code, label, kind, start_time, end_time, color, sort_order) VALUES (?, ?, 'WORK', ?, ?, '#64748B', 76) "
                        + "ON CONFLICT (code) DO NOTHING", code, (isNight(s, e) ? "Night " : "Shift ") + s + " - " + e,
                java.sql.Time.valueOf(s), java.sql.Time.valueOf(e));
        return code;
    }

    static boolean isNight(LocalTime s, LocalTime e) {
        return s != null && e != null && (s.getHour() >= 21 || (e.isBefore(s) && e.getHour() >= 4));
    }

    // ================================================================== one month

    @Transactional(readOnly = true)
    public RosterView month(long projectId, String monthText) {
        AuthenticatedUser me = me();
        if (!canView(me, projectId)) {
            throw AccessService.notFound("Project not found");
        }
        boolean manage = canManage(me, projectId);
        YearMonth ym = ym(monthText);
        Map<String, Object> p = project(projectId);
        List<Map<String, Object>> r = jdbc.queryForList("SELECT r.*, u.full_name AS by_name FROM rosters r LEFT JOIN users u ON u.id = r.published_by_user_id "
                + "WHERE r.project_id = ? AND r.month = ?", projectId, Date.valueOf(ym.atDay(1)));
        Map<String, Object> roster = r.isEmpty() ? null : r.get(0);
        Long rosterId = roster == null ? null : ((Number) roster.get("id")).longValue();
        int version = roster == null ? 0 : ((Number) roster.get("version")).intValue();

        List<String> days = new ArrayList<>();
        for (LocalDate d = ym.atDay(1); !d.isAfter(ym.atEndOfMonth()); d = d.plusDays(1)) {
            days.add(d.toString());
        }

        // team: people on the project now, plus anyone who already has cells this month
        Map<Long, Person> people = new LinkedHashMap<>();
        jdbc.query("SELECT u.id, u.full_name, u.employee_code, pa.project_role FROM project_assignments pa JOIN users u ON u.id = pa.user_id "
                + "WHERE pa.project_id = ? AND pa.active AND u.status = 'ACTIVE' ORDER BY CASE pa.project_role WHEN 'PROJECT_MANAGER' THEN 0 "
                + "WHEN 'TEAM_LEADER' THEN 1 ELSE 2 END, lower(u.full_name)", (rs) -> {
            people.put(rs.getLong("id"), new Person(rs.getLong("id"), rs.getString("full_name"), rs.getString("employee_code"),
                    rs.getString("project_role"), true, null, new LinkedHashMap<>()));
        }, projectId);
        int[] pending = {0};
        if (rosterId != null) {
            jdbc.query("SELECT e.*, u.full_name, u.employee_code FROM roster_entries e JOIN users u ON u.id = e.user_id WHERE e.roster_id = ? "
                    + "ORDER BY e.work_date", (rs) -> {
                long uid = rs.getLong("user_id");
                Person person = people.computeIfAbsent(uid, k -> {
                    try {
                        return new Person(uid, rs.getString("full_name"), rs.getString("employee_code"), null, false, null, new LinkedHashMap<>());
                    } catch (java.sql.SQLException e) {
                        throw new IllegalStateException(e);
                    }
                });
                String draft = rs.getString("draft_code");
                String pub = rs.getString("published_code");
                if (!java.util.Objects.equals(draft, pub)) {
                    pending[0]++;
                }
                person.cells().put(rs.getDate("work_date").toLocalDate().toString(),
                        new Cell(manage ? draft : null, version > 0 ? pub : null, rs.getString("note")));
            }, rosterId);
        }
        List<Person> list = new ArrayList<>();
        Map<Long, Integer> acks = new HashMap<>();
        if (rosterId != null) {
            jdbc.query("SELECT user_id, MAX(version) AS v FROM roster_acks WHERE roster_id = ? GROUP BY user_id",
                    (rs) -> {
                        acks.put(rs.getLong("user_id"), rs.getInt("v"));
                    }, rosterId);
        }
        for (Person x : people.values()) {
            if (!manage && x.userId() != me.userId() && version == 0) {
                continue;
            }
            list.add(new Person(x.userId(), x.name(), x.code(), x.projectRole(), x.onTeam(), acks.get(x.userId()), x.cells()));
        }
        return new RosterView(projectId, (String) p.get("project_name"), (String) p.get("client_name"), ym.toString(), rosterId,
                roster == null ? "NONE" : (String) roster.get("status"), version,
                roster == null || roster.get("published_at") == null ? null : ((Timestamp) roster.get("published_at")).toInstant(),
                roster == null ? null : (String) roster.get("by_name"), roster == null ? null : (String) roster.get("note"),
                manage, manage ? pending[0] : 0, days, list);
    }

    /** Saves changed cells into the draft. A null code empties the cell. */
    @Transactional
    public Map<String, Object> saveCells(long projectId, String monthText, CellsForm form) {
        AuthenticatedUser me = me();
        requireManage(me, projectId);
        YearMonth ym = ym(monthText);
        if (form == null || form.cells() == null || form.cells().isEmpty()) {
            throw bad("Nothing to save");
        }
        if (form.cells().size() > 5000) {
            throw bad("Too many cells at once");
        }
        long rosterId = ensureRoster(projectId, ym, me.userId());
        Set<String> codes = Set.copyOf(jdbc.queryForList("SELECT code FROM roster_shift_types", String.class));
        Set<Long> team = Set.copyOf(jdbc.queryForList("SELECT user_id FROM project_assignments WHERE project_id = ? AND active", Long.class, projectId));
        int n = 0;
        for (CellChange c : form.cells()) {
            if (c == null || c.userId() == null || c.date() == null) {
                continue;
            }
            LocalDate d = date(c.date());
            if (!YearMonth.from(d).equals(ym)) {
                throw bad("Date " + d + " is not in " + ym);
            }
            String code = c.code() == null || c.code().isBlank() ? null : c.code().trim().toUpperCase(Locale.ROOT);
            if (code != null && !codes.contains(code)) {
                throw bad("Unknown shift: " + c.code());
            }
            if (!team.contains(c.userId())) {
                Long has = jdbc.queryForObject("SELECT COUNT(*) FROM roster_entries WHERE roster_id = ? AND user_id = ?", Long.class, rosterId, c.userId());
                if (has == null || has == 0) {
                    throw bad("That person is not on this project's team");
                }
            }
            n += upsert(rosterId, c.userId(), d, code, false, "MANUAL", me.userId());
        }
        jdbc.update("UPDATE rosters SET updated_at = now() WHERE id = ?", rosterId);
        return Map.of("saved", n, "message", n + (n == 1 ? " cell saved" : " cells saved") + " (not published yet)");
    }

    /** Writes one cell. alsoPublish: the weekly import writes what really happened, so the team sees it at once. */
    public int upsert(long rosterId, long userId, LocalDate d, String code, boolean alsoPublish, String source, long by) {
        if (alsoPublish) {
            return jdbc.update("INSERT INTO roster_entries (roster_id, user_id, work_date, draft_code, published_code, source, updated_by_user_id) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (roster_id, user_id, work_date) DO UPDATE SET draft_code = EXCLUDED.draft_code, "
                            + "published_code = EXCLUDED.published_code, source = EXCLUDED.source, updated_at = now(), updated_by_user_id = EXCLUDED.updated_by_user_id "
                            + "WHERE roster_entries.draft_code IS DISTINCT FROM EXCLUDED.draft_code OR roster_entries.published_code IS DISTINCT FROM EXCLUDED.published_code",
                    rosterId, userId, Date.valueOf(d), code, code, source, by);
        }
        return jdbc.update("INSERT INTO roster_entries (roster_id, user_id, work_date, draft_code, source, updated_by_user_id) VALUES (?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (roster_id, user_id, work_date) DO UPDATE SET draft_code = EXCLUDED.draft_code, source = EXCLUDED.source, "
                        + "updated_at = now(), updated_by_user_id = EXCLUDED.updated_by_user_id WHERE roster_entries.draft_code IS DISTINCT FROM EXCLUDED.draft_code",
                rosterId, userId, Date.valueOf(d), code, source, by);
    }

    public long ensureRoster(long projectId, YearMonth ym, long by) {
        jdbc.update("INSERT INTO rosters (project_id, month, created_by_user_id) VALUES (?, ?, ?) ON CONFLICT (project_id, month) DO NOTHING",
                projectId, Date.valueOf(ym.atDay(1)), by);
        Long id = jdbc.queryForObject("SELECT id FROM rosters WHERE project_id = ? AND month = ?", Long.class, projectId, Date.valueOf(ym.atDay(1)));
        return id == null ? 0 : id;
    }

    /** Fills empty cells of this month from 4 weeks earlier, so the weekdays stay the same. */
    @Transactional
    public Map<String, Object> copyPrevious(long projectId, String monthText) {
        AuthenticatedUser me = me();
        requireManage(me, projectId);
        YearMonth ym = ym(monthText);
        long rosterId = ensureRoster(projectId, ym, me.userId());
        List<Long> team = jdbc.queryForList("SELECT user_id FROM project_assignments pa JOIN users u ON u.id = pa.user_id "
                + "WHERE pa.project_id = ? AND pa.active AND u.status = 'ACTIVE'", Long.class, projectId);
        int n = 0;
        for (Long uid : team) {
            for (LocalDate d = ym.atDay(1); !d.isAfter(ym.atEndOfMonth()); d = d.plusDays(1)) {
                LocalDate src = d.minusWeeks(4);
                List<String> code = jdbc.queryForList("SELECT COALESCE(e.published_code, e.draft_code) FROM roster_entries e JOIN rosters r ON r.id = e.roster_id "
                        + "WHERE r.project_id = ? AND e.user_id = ? AND e.work_date = ?", String.class, projectId, uid, Date.valueOf(src));
                if (code.isEmpty() || code.get(0) == null) {
                    continue;
                }
                n += jdbc.update("INSERT INTO roster_entries (roster_id, user_id, work_date, draft_code, source, updated_by_user_id) VALUES (?, ?, ?, ?, 'COPY', ?) "
                        + "ON CONFLICT (roster_id, user_id, work_date) DO UPDATE SET draft_code = EXCLUDED.draft_code, source = 'COPY', updated_at = now() "
                        + "WHERE roster_entries.draft_code IS NULL", rosterId, uid, Date.valueOf(d), code.get(0), me.userId());
            }
        }
        return Map.of("saved", n, "message", n == 0 ? "Nothing to copy: last month has no shifts for this team" : n + " cells filled from 4 weeks earlier");
    }

    @Transactional
    public Map<String, Object> publish(long projectId, String monthText, PublishForm form) {
        AuthenticatedUser me = me();
        requireManage(me, projectId);
        YearMonth ym = ym(monthText);
        long rosterId = ensureRoster(projectId, ym, me.userId());
        int changed = jdbc.update("UPDATE roster_entries SET published_code = draft_code WHERE roster_id = ? AND published_code IS DISTINCT FROM draft_code", rosterId);
        Integer filled = jdbc.queryForObject("SELECT COUNT(*) FROM roster_entries WHERE roster_id = ? AND published_code IS NOT NULL", Integer.class, rosterId);
        if (filled == null || filled == 0) {
            throw bad("The roster is empty. Fill some shifts first.");
        }
        String note = clean(form == null ? null : form.note(), 500);
        jdbc.update("UPDATE rosters SET status = 'PUBLISHED', version = version + 1, published_at = now(), published_by_user_id = ?, note = ?, "
                + "updated_at = now() WHERE id = ?", me.userId(), note, rosterId);
        Integer version = jdbc.queryForObject("SELECT version FROM rosters WHERE id = ?", Integer.class, rosterId);
        Map<String, Object> p = project(projectId);
        List<Long> team = jdbc.queryForList("SELECT DISTINCT user_id FROM roster_entries WHERE roster_id = ? AND user_id <> ?", Long.class, rosterId, me.userId());
        String month = ym.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH) + " " + ym.getYear();
        notifications.send(team, "ROSTER", (version != null && version > 1 ? "Roster updated: " : "New roster: ") + month,
                p.get("project_name") + ": your shifts for " + month + " are published. Open Roster to see them" + (note == null ? "." : ". Note: " + note),
                null, projectId);
        audit.record("ROSTER_PUBLISHED", "PROJECT", projectId, null, projectId, null, Map.of("month", ym.toString(), "version", version == null ? 0 : version,
                "changedCells", changed));
        return Map.of("version", version == null ? 0 : version, "message", "Published (version " + version + "). " + team.size() + " people were told.");
    }

    @Transactional
    public Map<String, Object> acknowledge(long projectId, String monthText) {
        AuthenticatedUser me = me();
        if (!canView(me, projectId)) {
            throw AccessService.notFound("Project not found");
        }
        YearMonth ym = ym(monthText);
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, version FROM rosters WHERE project_id = ? AND month = ?", projectId, Date.valueOf(ym.atDay(1)));
        if (r.isEmpty() || ((Number) r.get(0).get("version")).intValue() == 0) {
            throw bad("This roster is not published yet");
        }
        jdbc.update("INSERT INTO roster_acks (roster_id, user_id, version) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
                r.get(0).get("id"), me.userId(), r.get(0).get("version"));
        return Map.of("message", "Thank you. Your lead can see you have read it.");
    }

    /** My published shifts of one month, across all my projects. */
    @Transactional(readOnly = true)
    public MyRoster mine(String monthText) {
        AuthenticatedUser me = me();
        YearMonth ym = ym(monthText);
        List<MyShift> shifts = jdbc.query("SELECT e.work_date, e.published_code, p.id, p.project_name FROM roster_entries e JOIN rosters r ON r.id = e.roster_id "
                        + "JOIN projects p ON p.id = r.project_id WHERE e.user_id = ? AND r.month = ? AND r.version > 0 AND e.published_code IS NOT NULL ORDER BY e.work_date",
                (rs, i) -> new MyShift(rs.getDate("work_date").toLocalDate().toString(), rs.getString("published_code"), rs.getLong("id"),
                        rs.getString("project_name")), me.userId(), Date.valueOf(ym.atDay(1)));
        List<Map<String, Object>> rosters = JsonSafe.rows(jdbc.queryForList("SELECT r.project_id AS \"projectId\", p.project_name AS project, r.version, "
                + "r.published_at AS \"publishedAt\", (SELECT MAX(a.version) FROM roster_acks a WHERE a.roster_id = r.id AND a.user_id = ?) AS \"ackedVersion\" "
                + "FROM rosters r JOIN projects p ON p.id = r.project_id WHERE r.month = ? AND r.version > 0 AND EXISTS "
                + "(SELECT 1 FROM roster_entries e WHERE e.roster_id = r.id AND e.user_id = ?)", me.userId(), Date.valueOf(ym.atDay(1)), me.userId()));
        return new MyRoster(ym.toString(), shifts, rosters);
    }

    /** The published shift of one person on one day (any project). Used by the live attendance board. */
    public String shiftOf(long userId, LocalDate day) {
        List<String> r = jdbc.queryForList("SELECT e.published_code FROM roster_entries e JOIN rosters x ON x.id = e.roster_id "
                + "WHERE e.user_id = ? AND e.work_date = ? AND x.version > 0 AND e.published_code IS NOT NULL ORDER BY e.updated_at DESC LIMIT 1",
                String.class, userId, Date.valueOf(day));
        return r.isEmpty() ? null : r.get(0);
    }

    // ================================================================== weekly results

    /** Counts per person for a date range: shifts, night shifts, OT, leave, UPL, and what attendance shows. */
    @Transactional(readOnly = true)
    public WeekResult weekResults(long projectId, String fromText, String toText) {
        AuthenticatedUser me = me();
        if (!canView(me, projectId)) {
            throw AccessService.notFound("Project not found");
        }
        LocalDate to = toText == null || toText.isBlank() ? LocalDate.now(ZONE) : date(toText);
        LocalDate from = fromText == null || fromText.isBlank() ? to.minusDays(6) : date(fromText);
        if (from.isAfter(to) || from.plusDays(62).isBefore(to)) {
            throw bad("Choose up to 62 days");
        }
        return new WeekResult(projectId, from.toString(), to.toString(), results(projectId, from, to, canManage(me, projectId) || access.seesEverything(me) ? null : me.userId()));
    }

    public List<PersonWeek> results(long projectId, LocalDate from, LocalDate to, Long onlyUser) {
        Map<String, Map<String, Object>> types = new HashMap<>();
        for (Map<String, Object> t : jdbc.queryForList("SELECT code, kind, start_time, end_time FROM roster_shift_types")) {
            types.put((String) t.get("code"), t);
        }
        Map<Long, int[]> counts = new LinkedHashMap<>();
        Map<Long, String[]> names = new LinkedHashMap<>();
        Map<Long, Map<LocalDate, String>> plan = new HashMap<>();
        jdbc.query("SELECT e.user_id, e.work_date, e.published_code, u.full_name, u.employee_code FROM roster_entries e JOIN rosters r ON r.id = e.roster_id "
                + "JOIN users u ON u.id = e.user_id WHERE r.project_id = ? AND r.version > 0 AND e.work_date BETWEEN ? AND ? AND e.published_code IS NOT NULL"
                + (onlyUser == null ? "" : " AND e.user_id = " + onlyUser.longValue()) + " ORDER BY lower(u.full_name), e.work_date", (rs) -> {
            long uid = rs.getLong("user_id");
            names.putIfAbsent(uid, new String[] {rs.getString("full_name"), rs.getString("employee_code")});
            int[] c = counts.computeIfAbsent(uid, k -> new int[8]);
            String code = rs.getString("published_code");
            plan.computeIfAbsent(uid, k -> new HashMap<>()).put(rs.getDate("work_date").toLocalDate(), code);
            Map<String, Object> t = types.get(code);
            String kind = t == null ? "WORK" : (String) t.get("kind");
            switch (kind) {
                case "WORK" -> {
                    c[0]++;
                    LocalTime s = t == null || t.get("start_time") == null ? null : ((java.sql.Time) t.get("start_time")).toLocalTime();
                    LocalTime e = t == null || t.get("end_time") == null ? null : ((java.sql.Time) t.get("end_time")).toLocalTime();
                    if (isNight(s, e)) {
                        c[1]++;
                    }
                    if ("OT".equals(code)) {
                        c[2]++;
                    }
                }
                case "OFF" -> c[3]++;
                case "LEAVE" -> {
                    if ("UPL".equals(code)) {
                        c[5]++;
                    } else {
                        c[4]++;
                    }
                }
                default -> c[6]++;
            }
        }, projectId, Date.valueOf(from), Date.valueOf(to));

        List<PersonWeek> out = new ArrayList<>();
        for (Map.Entry<Long, int[]> en : counts.entrySet()) {
            long uid = en.getKey();
            int[] c = en.getValue();
            int punched = 0;
            int missed = 0;
            int late = 0;
            long worked = 0;
            Map<LocalDate, Map<String, Object>> days = new HashMap<>();
            for (Map<String, Object> d : jdbc.queryForList("SELECT work_date, punch_in_at, worked_minutes, punch_out_at FROM attendance_days "
                    + "WHERE user_id = ? AND work_date BETWEEN ? AND ?", uid, Date.valueOf(from), Date.valueOf(to))) {
                days.put(((Date) d.get("work_date")).toLocalDate(), d);
            }
            for (Map.Entry<LocalDate, String> pe : plan.getOrDefault(uid, Map.of()).entrySet()) {
                Map<String, Object> t = types.get(pe.getValue());
                if (t == null || !"WORK".equals(t.get("kind"))) {
                    continue;
                }
                Map<String, Object> day = days.get(pe.getKey());
                if (day == null) {
                    missed++;
                    continue;
                }
                punched++;
                if (day.get("worked_minutes") != null) {
                    worked += ((Number) day.get("worked_minutes")).longValue();
                }
                if (t.get("start_time") != null) {
                    LocalTime start = ((java.sql.Time) t.get("start_time")).toLocalTime();
                    LocalTime in = ((Timestamp) day.get("punch_in_at")).toInstant().atZone(ZONE).toLocalTime();
                    if (in.isAfter(start.plusMinutes(LATE_MINUTES)) && in.isBefore(start.plusHours(8))) {
                        late++;
                    }
                }
            }
            String[] nm = names.get(uid);
            out.add(new PersonWeek(uid, nm[0], nm[1], c[0], c[1], c[2], c[3], c[4], c[5], c[6], punched, missed, late, worked));
        }
        return out;
    }

    // ================================================================== helpers

    public Map<String, Object> project(long projectId) {
        List<Map<String, Object>> p = jdbc.queryForList("SELECT p.project_name, c.client_name FROM projects p JOIN clients c ON c.id = p.client_id "
                + "WHERE p.id = ?", projectId);
        if (p.isEmpty()) {
            throw AccessService.notFound("Project not found");
        }
        return p.get(0);
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    public AuditService audit() {
        return audit;
    }

    static YearMonth ym(String text) {
        if (text == null || text.isBlank()) {
            return YearMonth.now(ZONE);
        }
        try {
            YearMonth m = YearMonth.parse(text.trim().substring(0, Math.min(7, text.trim().length())));
            if (m.getYear() < 2000 || m.getYear() > 2100) {
                throw bad("Month is out of range");
            }
            return m;
        } catch (DateTimeParseException e) {
            throw bad("Month must look like 2026-12");
        }
    }

    static LocalDate date(String text) {
        try {
            return LocalDate.parse(text.trim().substring(0, Math.min(10, text.trim().length())));
        } catch (DateTimeParseException | NullPointerException e) {
            throw bad("Date must look like 2026-12-31");
        }
    }

    static LocalTime time(String text, String label) {
        try {
            return LocalTime.parse(text.trim().length() == 4 ? "0" + text.trim() : text.trim());
        } catch (DateTimeParseException | NullPointerException e) {
            throw bad(label + " must look like 08:00");
        }
    }

    static String clean(String v, int max) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String s = v.strip().replaceAll("[\\p{Cntrl}]", " ");
        return s.length() > max ? s.substring(0, max) : s;
    }

    static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}

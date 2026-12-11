package com.sumasoft.tracking.attendance;

import com.sumasoft.tracking.audit.AuditService;
import com.sumasoft.tracking.auth.AccessService;
import com.sumasoft.tracking.auth.AuthenticatedUser;
import com.sumasoft.tracking.rbac.RbacService;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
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
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Step 48: who is really on shift.
 *  - Every open Suma Tracking page sends a "pulse" each minute: was the keyboard / mouse used, is the page on screen.
 *    Pulses are kept in 5-minute slots (attendance_pulses).
 *  - The live board compares each person's shift (published roster, else the shift in their profile) with
 *    punch in / break / punch out and the pulses: Active, Not active, Offline, On break, Not in, Left early ...
 *  - The activity report (Excel) lists every day and every gap (offline / not active) of one person.
 *
 * Note: a web page can only see activity in its own tab, unless Chrome's idle detection is allowed (then any keyboard /
 * mouse use on the computer counts). "Offline" means Suma Tracking was closed, the laptop slept, or the network was off.
 *
 * Where to change things later: the minutes in OFFLINE_AFTER / IDLE_AFTER / GAP_MIN below.
 */
@Service
public class ShiftWatchService {

    static final ZoneId ZONE = AttendanceService.ZONE;
    static final int SLOT = 5;              // minutes per slot
    static final int OFFLINE_AFTER = 8;      // no pulse for this many minutes = offline
    static final int IDLE_AFTER = 15;        // no keyboard / mouse for this many minutes = not active
    static final int GAP_MIN = 10;           // gaps shorter than this are not listed

    private final AccessService access;
    private final RbacService rbac;
    private final AuditService audit;
    private final JdbcTemplate jdbc;

    public ShiftWatchService(AccessService access, RbacService rbac, AuditService audit, DataSource dataSource) {
        this.access = access;
        this.rbac = rbac;
        this.audit = audit;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    public record PulseForm(Boolean active, Boolean visible) {
    }

    public record Shift(String code, String label, String kind, String start, String end, String source, String color) {
    }

    public record Gap(String from, String to, int minutes, String kind, String note) {
    }

    public record LiveRow(long userId, String name, String code, String designation, Shift shift, boolean inShift, String state,
                          String stateNote, String punchIn, String punchOut, String dayStatus, String lastSeen, String lastActive,
                          int activeMinutes, int onlineMinutes, int offlineMinutes, String windowFrom, String windowTo, String shiftFrom,
                          String shiftTo, String timeline, List<Gap> gaps) {
    }

    public record Coverage(String code, String label, String color, String start, String end, int planned, int punched, int active, boolean now) {
    }

    public record Live(String date, String now, List<Coverage> coverage, List<LiveRow> people, boolean pulsesSeen) {
    }

    // ================================================================== pulse (from every open page)

    @Transactional
    public Map<String, Object> pulse(PulseForm f) {
        AuthenticatedUser me = access.current();
        Instant now = Instant.now();
        Instant slot = Instant.ofEpochSecond(now.getEpochSecond() / (SLOT * 60L) * (SLOT * 60L));
        List<Long> day = jdbc.queryForList("SELECT id FROM attendance_days WHERE user_id = ? AND status <> 'CLOSED' ORDER BY work_date DESC LIMIT 1",
                Long.class, me.userId());
        boolean active = f != null && Boolean.TRUE.equals(f.active());
        boolean visible = f != null && Boolean.TRUE.equals(f.visible());
        jdbc.update("INSERT INTO attendance_pulses (user_id, slot, day_id, active, visible) VALUES (?, ?, ?, ?, ?) ON CONFLICT (user_id, slot) DO UPDATE SET "
                        + "active = attendance_pulses.active OR EXCLUDED.active, visible = attendance_pulses.visible OR EXCLUDED.visible, "
                        + "day_id = COALESCE(attendance_pulses.day_id, EXCLUDED.day_id)",
                me.userId(), Timestamp.from(slot), day.isEmpty() ? null : day.get(0), active, visible);
        return Map.of("ok", true);
    }

    // ================================================================== live board

    @Transactional(readOnly = true)
    public Live live(String dateText) {
        AuthenticatedUser me = access.current();
        rbac.require(me, AttendanceService.VIEW, AttendanceService.MANAGE);
        LocalDate today = LocalDate.now(ZONE);
        LocalDate day = dateText == null || dateText.isBlank() ? today : LocalDate.parse(dateText.trim());
        Instant now = Instant.now();
        Map<String, Map<String, Object>> types = types();
        Map<String, Coverage> cov = new LinkedHashMap<>();
        List<LiveRow> rows = new ArrayList<>();
        for (Long uid : visibleUsers(me)) {
            LiveRow r = row(uid, day, now, types, false);
            if (r == null) {
                continue;
            }
            rows.add(r);
            Shift s = r.shift();
            if (s != null && "WORK".equals(s.kind())) {
                Coverage c = cov.get(s.code());
                boolean punched = r.punchIn() != null;
                boolean act = "ACTIVE".equals(r.state());
                cov.put(s.code(), new Coverage(s.code(), s.label(), s.color(), s.start(), s.end(),
                        (c == null ? 0 : c.planned()) + 1, (c == null ? 0 : c.punched()) + (punched ? 1 : 0),
                        (c == null ? 0 : c.active()) + (act ? 1 : 0), r.inShift() || (c != null && c.now())));
            }
        }
        rows.sort((a, b) -> Integer.compare(rank(a), rank(b)) != 0 ? Integer.compare(rank(a), rank(b)) : a.name().compareToIgnoreCase(b.name()));
        Long seen = jdbc.queryForObject("SELECT COUNT(*) FROM attendance_pulses WHERE slot > now() - interval '2 days'", Long.class);
        List<Coverage> coverage = new ArrayList<>(cov.values());
        coverage.sort((a, b) -> String.valueOf(a.start()).compareTo(String.valueOf(b.start())));
        return new Live(day.toString(), now.toString(), coverage, rows, seen != null && seen > 0);
    }

    /** Problems first: offline / not active in shift, then not in, then the rest. */
    private static int rank(LiveRow r) {
        return switch (r.state()) {
            case "OFFLINE" -> 0;
            case "IDLE" -> 1;
            case "NOT_IN" -> 2;
            case "LEFT_EARLY" -> 3;
            case "ON_BREAK" -> 4;
            case "ACTIVE" -> 5;
            case "EXTRA" -> 6;
            default -> 7;
        };
    }

    /** One person's day: shift window, punches, pulses, gaps. */
    @Transactional(readOnly = true)
    public LiveRow person(long userId, String dateText) {
        AuthenticatedUser me = access.current();
        rbac.require(me, AttendanceService.VIEW, AttendanceService.MANAGE);
        if (!visibleUsers(me).contains(userId)) {
            throw AccessService.notFound("Employee not found");
        }
        LocalDate day = dateText == null || dateText.isBlank() ? LocalDate.now(ZONE) : LocalDate.parse(dateText.trim());
        LiveRow r = row(userId, day, Instant.now(), types(), true);
        if (r == null) {
            throw AccessService.notFound("Employee not found");
        }
        return r;
    }

    private LiveRow row(long uid, LocalDate day, Instant now, Map<String, Map<String, Object>> types, boolean withGaps) {
        List<Map<String, Object>> u = jdbc.queryForList("SELECT full_name, employee_code, designation, shift_start, shift_end, weekly_off "
                + "FROM users WHERE id = ? AND status = 'ACTIVE'", uid);
        if (u.isEmpty()) {
            return null;
        }
        Map<String, Object> user = u.get(0);
        Shift shift = shiftFor(uid, day, user, types);
        Instant[] win = window(shift, day);
        // a night shift that started yesterday may still be running this morning
        if (day.equals(LocalDate.now(ZONE))) {
            Shift y = shiftFor(uid, day.minusDays(1), user, types);
            Instant[] yw = window(y, day.minusDays(1));
            if (y != null && "WORK".equals(y.kind()) && yw[1].isAfter(now) && !yw[0].isAfter(now)) {
                shift = y;
                win = yw;
            }
        }
        boolean work = shift != null && "WORK".equals(shift.kind());
        boolean inShift = work && !now.isBefore(win[0]) && now.isBefore(win[1]);

        List<Map<String, Object>> d = jdbc.queryForList("SELECT id, punch_in_at, punch_out_at, status FROM attendance_days WHERE user_id = ? "
                + "AND punch_in_at < ? AND COALESCE(punch_out_at, now()) > ? ORDER BY punch_in_at DESC LIMIT 1", uid, Timestamp.from(win[1]), Timestamp.from(win[0]));
        if (d.isEmpty()) {
            d = jdbc.queryForList("SELECT id, punch_in_at, punch_out_at, status FROM attendance_days WHERE user_id = ? AND work_date = ?", uid, Date.valueOf(day));
        }
        Map<String, Object> dayRow = d.isEmpty() ? null : d.get(0);
        Instant in = dayRow == null ? null : ((Timestamp) dayRow.get("punch_in_at")).toInstant();
        Instant out = dayRow == null || dayRow.get("punch_out_at") == null ? null : ((Timestamp) dayRow.get("punch_out_at")).toInstant();
        String status = dayRow == null ? null : (String) dayRow.get("status");

        // timeline window: the shift +/- 1 hour, widened to the punches
        Instant from = win[0].minus(Duration.ofHours(work ? 1 : 0));
        Instant to = win[1].plus(Duration.ofHours(work ? 1 : 0));
        if (in != null && in.isBefore(from)) {
            from = in;
        }
        if (out != null && out.isAfter(to)) {
            to = out;
        }
        from = floor(from);
        int n = (int) Math.min(400, Math.max(1, ChronoUnit.MINUTES.between(from, to) / SLOT));
        to = from.plus(Duration.ofMinutes((long) n * SLOT));

        Map<Instant, boolean[]> pulses = new HashMap<>();
        jdbc.query("SELECT slot, active, visible FROM attendance_pulses WHERE user_id = ? AND slot >= ? AND slot < ?", (rs) -> {
            pulses.put(rs.getTimestamp("slot").toInstant(), new boolean[] {rs.getBoolean("active"), rs.getBoolean("visible")});
        }, uid, Timestamp.from(from), Timestamp.from(to));
        List<Instant[]> breaks = new ArrayList<>();
        if (dayRow != null) {
            jdbc.query("SELECT started_at, ended_at FROM attendance_breaks WHERE day_id = ?", (rs) -> {
                breaks.add(new Instant[] {rs.getTimestamp("started_at").toInstant(), rs.getTimestamp("ended_at") == null ? now : rs.getTimestamp("ended_at").toInstant()});
            }, dayRow.get("id"));
        }
        // slot letters: A active, o open but not active, b break, x offline while punched in, . nothing, f future
        StringBuilder tl = new StringBuilder(n);
        int activeMin = 0;
        int onlineMin = 0;
        int offlineMin = 0;
        Instant lastSeen = null;
        Instant lastActive = null;
        for (int i = 0; i < n; i++) {
            Instant s = from.plus(Duration.ofMinutes((long) i * SLOT));
            boolean[] p = pulses.get(s);
            boolean punched = in != null && !s.plus(Duration.ofMinutes(SLOT)).isBefore(in) && (out == null || s.isBefore(out));
            boolean onBreak = false;
            for (Instant[] b : breaks) {
                if (s.plus(Duration.ofMinutes(SLOT)).isAfter(b[0]) && s.isBefore(b[1])) {
                    onBreak = true;
                    break;
                }
            }
            char c;
            if (s.isAfter(now)) {
                c = 'f';
            } else if (onBreak) {
                c = 'b';
            } else if (p != null && p[0]) {
                c = 'A';
            } else if (p != null) {
                c = 'o';
            } else if (punched) {
                c = 'x';
            } else {
                c = '.';
            }
            if (p != null) {
                onlineMin += SLOT;
                lastSeen = s.plus(Duration.ofMinutes(SLOT));
                if (p[0]) {
                    activeMin += SLOT;
                    lastActive = s.plus(Duration.ofMinutes(SLOT));
                }
            }
            if (c == 'x' && (!work || (!s.isBefore(win[0]) && s.isBefore(win[1])))) {
                offlineMin += SLOT;
            }
            tl.append(c);
        }
        // the very latest pulse may be in the current slot or before the window
        List<Timestamp> last = jdbc.queryForList("SELECT MAX(slot) FROM attendance_pulses WHERE user_id = ?", Timestamp.class, uid);
        if (!last.isEmpty() && last.get(0) != null) {
            Instant l = last.get(0).toInstant().plus(Duration.ofMinutes(SLOT));
            lastSeen = lastSeen == null || l.isAfter(lastSeen) ? l : lastSeen;
        }
        List<Timestamp> lastA = jdbc.queryForList("SELECT MAX(slot) FROM attendance_pulses WHERE user_id = ? AND active", Timestamp.class, uid);
        if (!lastA.isEmpty() && lastA.get(0) != null) {
            Instant l = lastA.get(0).toInstant().plus(Duration.ofMinutes(SLOT));
            lastActive = lastActive == null || l.isAfter(lastActive) ? l : lastActive;
        }

        String state;
        String note;
        boolean today = !now.isBefore(from) && now.isBefore(to.plus(Duration.ofHours(12)));
        long sinceSeen = lastSeen == null ? 99999 : Duration.between(lastSeen, now).toMinutes();
        long sinceActive = lastActive == null ? 99999 : Duration.between(lastActive, now).toMinutes();
        if (shift != null && !"WORK".equals(shift.kind())) {
            state = shift.kind().equals("OFF") ? "DAY_OFF" : shift.kind().equals("LEAVE") ? "LEAVE" : "ABSENT";
            note = shift.label();
            if (in != null && out == null) {
                state = "EXTRA";
                note = "Working on a day marked " + shift.label();
            }
        } else if ("ON_BREAK".equals(status)) {
            state = "ON_BREAK";
            note = "On break";
        } else if (in != null && out == null && today) {
            if (sinceSeen > OFFLINE_AFTER) {
                state = "OFFLINE";
                note = lastSeen == null ? "Punched in, but Suma Tracking has not been open" : "No sign of the computer for " + mins(sinceSeen);
            } else if (sinceActive > IDLE_AFTER) {
                state = "IDLE";
                note = "Online, but no keyboard or mouse for " + mins(sinceActive);
            } else {
                state = "ACTIVE";
                note = inShift ? "Working in shift" : (work ? "Working outside the shift" : "Working");
            }
        } else if (out != null) {
            state = work && out.isBefore(win[1]) && now.isBefore(win[1].plus(Duration.ofHours(6))) ? "LEFT_EARLY" : "DONE";
            note = "Punched out at " + hm(out) + (state.equals("LEFT_EARLY") ? ", shift ends " + hm(win[1]) : "");
        } else if (inShift) {
            long late = Duration.between(win[0], now).toMinutes();
            state = "NOT_IN";
            note = "Shift started " + mins(late) + " ago, not punched in";
        } else if (work && now.isBefore(win[0])) {
            state = "UPCOMING";
            note = "Shift starts at " + hm(win[0]);
        } else if (work) {
            state = "MISSED";
            note = "No punch in for this shift";
        } else {
            state = "NO_SHIFT";
            note = "No shift planned";
        }

        List<Gap> gaps = withGaps ? gaps(tl.toString(), from, uid, dayRow) : List.of();
        return new LiveRow(uid, (String) user.get("full_name"), (String) user.get("employee_code"), (String) user.get("designation"), shift, inShift,
                state, note, in == null ? null : in.toString(), out == null ? null : out.toString(), status,
                lastSeen == null ? null : lastSeen.toString(), lastActive == null ? null : lastActive.toString(),
                activeMin, onlineMin, offlineMin, from.toString(), to.toString(), work ? win[0].toString() : null, work ? win[1].toString() : null,
                tl.toString(), gaps);
    }

    /** Offline and not-active periods of at least GAP_MIN minutes, plus the idle-check answers. */
    private List<Gap> gaps(String tl, Instant from, long uid, Map<String, Object> dayRow) {
        List<Gap> out = new ArrayList<>();
        boolean anyPulse = tl.indexOf('A') >= 0 || tl.indexOf('o') >= 0;
        int i = 0;
        while (i < tl.length()) {
            char c = tl.charAt(i);
            int j = i;
            while (j < tl.length() && tl.charAt(j) == c) {
                j++;
            }
            int minutes = (j - i) * SLOT;
            if (c == 'x' && minutes >= GAP_MIN && anyPulse) {
                out.add(new Gap(from.plus(Duration.ofMinutes((long) i * SLOT)).toString(), from.plus(Duration.ofMinutes((long) j * SLOT)).toString(),
                        minutes, "OFFLINE", "Punched in, but Suma Tracking was closed or the computer was off / asleep"));
            } else if (c == 'o' && minutes >= IDLE_AFTER) {
                out.add(new Gap(from.plus(Duration.ofMinutes((long) i * SLOT)).toString(), from.plus(Duration.ofMinutes((long) j * SLOT)).toString(),
                        minutes, "NOT_ACTIVE", "Online, but no keyboard or mouse"));
            } else if (c == 'b' && minutes >= SLOT) {
                out.add(new Gap(from.plus(Duration.ofMinutes((long) i * SLOT)).toString(), from.plus(Duration.ofMinutes((long) j * SLOT)).toString(),
                        minutes, "BREAK", "Break"));
            }
            i = j;
        }
        if (dayRow != null) {
            jdbc.query("SELECT idle_from, idle_to, answer, break_type, note FROM attendance_idle WHERE day_id = ? ORDER BY idle_from", (rs) -> {
                Instant a = rs.getTimestamp("idle_from").toInstant();
                Instant b = rs.getTimestamp("idle_to").toInstant();
                out.add(new Gap(a.toString(), b.toString(), (int) Duration.between(a, b).toMinutes(), "IDLE_CHECK",
                        "Idle check answered: " + ("WORKING".equals(rs.getString("answer")) ? "I was working" : "Break " + nz(rs.getString("break_type")))
                                + (rs.getString("note") == null ? "" : " (" + rs.getString("note") + ")")));
            }, dayRow.get("id"));
        }
        out.sort((a, b) -> a.from().compareTo(b.from()));
        return out;
    }

    // ================================================================== activity report (Excel)

    @Transactional(readOnly = true)
    public byte[] report(long userId, String fromText, String toText) {
        AuthenticatedUser me = access.current();
        rbac.require(me, AttendanceService.VIEW, AttendanceService.MANAGE, "ATTENDANCE_REPORTS");
        if (!visibleUsers(me).contains(userId)) {
            throw AccessService.notFound("Employee not found");
        }
        LocalDate to = toText == null || toText.isBlank() ? LocalDate.now(ZONE) : LocalDate.parse(toText.trim());
        LocalDate from = fromText == null || fromText.isBlank() ? to.withDayOfMonth(1) : LocalDate.parse(fromText.trim());
        if (from.isAfter(to) || from.plusDays(92).isBefore(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose up to 92 days");
        }
        Map<String, Map<String, Object>> types = types();
        Instant now = Instant.now();
        List<Map<String, Object>> u = jdbc.queryForList("SELECT full_name, employee_code, designation, shift_start, shift_end, weekly_off FROM users WHERE id = ?", userId);
        if (u.isEmpty()) {
            throw AccessService.notFound("Employee not found");
        }
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream bout = new ByteArrayOutputStream()) {
            CellStyle head = wb.createCellStyle();
            Font bold = wb.createFont();
            bold.setBold(true);
            head.setFont(bold);
            head.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            head.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            CellStyle red = wb.createCellStyle();
            Font rf = wb.createFont();
            rf.setColor(IndexedColors.RED.getIndex());
            rf.setBold(true);
            red.setFont(rf);

            Sheet days = wb.createSheet("Days");
            Sheet gapsSheet = wb.createSheet("Gaps (offline, not active)");
            String[] dh = {"Date", "Day", "Shift", "Shift time", "Punch in", "Punch out", "Late (min)", "Left early (min)", "Worked (h:mm)",
                    "Active (min)", "Online (min)", "Offline in shift (min)", "Offline gaps", "Not active gaps", "Idle checks", "Result"};
            String[] gh = {"Date", "From", "To", "Minutes", "What", "Detail"};
            Row r0 = days.createRow(0);
            r0.createCell(0).setCellValue("Attendance and activity: " + u.get(0).get("full_name") + " (" + u.get(0).get("employee_code") + "), "
                    + from + " to " + to);
            r0.getCell(0).setCellStyle(head);
            Row h = days.createRow(2);
            for (int c = 0; c < dh.length; c++) {
                h.createCell(c).setCellValue(dh[c]);
                h.getCell(c).setCellStyle(head);
            }
            Row gh0 = gapsSheet.createRow(0);
            for (int c = 0; c < gh.length; c++) {
                gh0.createCell(c).setCellValue(gh[c]);
                gh0.getCell(c).setCellStyle(head);
            }
            int rr = 3;
            int gr = 1;
            DateTimeFormatter tf = DateTimeFormatter.ofPattern("HH:mm").withZone(ZONE);
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                LiveRow row = row(userId, d, now, types, true);
                if (row == null) {
                    // the person is no longer active: still list the punches
                    break;
                }
                Shift s = row.shift();
                boolean work = s != null && "WORK".equals(s.kind());
                Instant[] win = window(s, d);
                Instant in = row.punchIn() == null ? null : Instant.parse(row.punchIn());
                Instant out = row.punchOut() == null ? null : Instant.parse(row.punchOut());
                long late = work && in != null && in.isAfter(win[0]) ? Duration.between(win[0], in).toMinutes() : 0;
                long early = work && out != null && out.isBefore(win[1]) ? Duration.between(out, win[1]).toMinutes() : 0;
                long worked = in == null ? 0 : Duration.between(in, out == null ? (d.equals(LocalDate.now(ZONE)) ? now : in) : out).toMinutes();
                int offGaps = 0;
                int idleGaps = 0;
                int checks = 0;
                for (Gap g : row.gaps()) {
                    switch (g.kind()) {
                        case "OFFLINE" -> offGaps++;
                        case "NOT_ACTIVE" -> idleGaps++;
                        case "IDLE_CHECK" -> checks++;
                        default -> { }
                    }
                    if (!"BREAK".equals(g.kind())) {
                        Row grow = gapsSheet.createRow(gr++);
                        grow.createCell(0).setCellValue(d.toString());
                        grow.createCell(1).setCellValue(tf.format(Instant.parse(g.from())));
                        grow.createCell(2).setCellValue(tf.format(Instant.parse(g.to())));
                        grow.createCell(3).setCellValue(g.minutes());
                        grow.createCell(4).setCellValue(g.kind().replace('_', ' '));
                        grow.createCell(5).setCellValue(g.note());
                        if ("OFFLINE".equals(g.kind())) {
                            grow.getCell(4).setCellStyle(red);
                        }
                    }
                }
                String result;
                if (!work) {
                    result = s == null ? (in == null ? "No shift" : "Worked without a planned shift") : (in == null ? s.label() : "Worked on " + s.label());
                } else if (in == null) {
                    result = d.isAfter(LocalDate.now(ZONE)) ? "Upcoming" : "MISSED SHIFT";
                } else {
                    List<String> bad = new ArrayList<>();
                    if (late > 15) {
                        bad.add("late " + late + " min");
                    }
                    if (early > 15) {
                        bad.add("left " + early + " min early");
                    }
                    if (row.offlineMinutes() >= 30) {
                        bad.add("offline " + row.offlineMinutes() + " min in shift");
                    }
                    result = bad.isEmpty() ? "OK" : String.join(", ", bad);
                }
                Row x = days.createRow(rr++);
                x.createCell(0).setCellValue(d.toString());
                x.createCell(1).setCellValue(d.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH));
                x.createCell(2).setCellValue(s == null ? "-" : s.label());
                x.createCell(3).setCellValue(work ? s.start() + " - " + s.end() : "-");
                x.createCell(4).setCellValue(in == null ? "-" : tf.format(in));
                x.createCell(5).setCellValue(out == null ? (in == null ? "-" : "not punched out") : tf.format(out));
                x.createCell(6).setCellValue(late);
                x.createCell(7).setCellValue(early);
                x.createCell(8).setCellValue(String.format("%d:%02d", worked / 60, worked % 60));
                x.createCell(9).setCellValue(row.activeMinutes());
                x.createCell(10).setCellValue(row.onlineMinutes());
                x.createCell(11).setCellValue(row.offlineMinutes());
                x.createCell(12).setCellValue(offGaps);
                x.createCell(13).setCellValue(idleGaps);
                x.createCell(14).setCellValue(checks);
                x.createCell(15).setCellValue(result);
                if (!"OK".equals(result) && !result.startsWith("No shift") && !result.equals("Upcoming") && work) {
                    x.getCell(15).setCellStyle(red);
                }
            }
            Row note = days.createRow(rr + 1);
            note.createCell(0).setCellValue("Active = keyboard or mouse used. Online = Suma Tracking open. Offline = punched in but Suma Tracking closed, "
                    + "or the computer was off / asleep / without network. Activity is only known from the day the Step 48 update was installed.");
            for (int c = 0; c < dh.length; c++) {
                days.setColumnWidth(c, c == 15 ? 11000 : c == 2 ? 7000 : 3600);
            }
            gapsSheet.setColumnWidth(5, 16000);
            gapsSheet.setColumnWidth(4, 4200);
            days.createFreezePane(0, 3);
            wb.write(bout);
            audit.record("ATTENDANCE_ACTIVITY_DOWNLOADED", "USER", userId, null, null, null, Map.of("from", from.toString(), "to", to.toString()));
            return bout.toByteArray();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not make the Excel file");
        }
    }

    /** Same rule as the attendance board: everyone for the Super Admin, otherwise people who share an active project. */
    private Set<Long> visibleUsers(AuthenticatedUser me) {
        if (access.isSuperAdmin(me) || access.seesEverything(me)) {
            return new java.util.LinkedHashSet<>(jdbc.queryForList("SELECT id FROM users WHERE status = 'ACTIVE' ORDER BY full_name", Long.class));
        }
        Set<Long> ids = new java.util.LinkedHashSet<>(jdbc.queryForList("SELECT DISTINCT other.user_id FROM project_assignments mine "
                + "JOIN project_assignments other ON other.project_id = mine.project_id AND other.active "
                + "JOIN users u ON u.id = other.user_id AND u.status = 'ACTIVE' WHERE mine.user_id = ? AND mine.active", Long.class, me.userId()));
        ids.add(me.userId());
        return ids;
    }

    // ================================================================== shifts

    private Map<String, Map<String, Object>> types() {
        Map<String, Map<String, Object>> t = new HashMap<>();
        for (Map<String, Object> m : jdbc.queryForList("SELECT code, label, kind, start_time, end_time, color FROM roster_shift_types")) {
            t.put((String) m.get("code"), m);
        }
        return t;
    }

    /** The published roster shift of the day, else the shift in the employee profile (with weekly offs). */
    private Shift shiftFor(long uid, LocalDate day, Map<String, Object> user, Map<String, Map<String, Object>> types) {
        List<String> code = jdbc.queryForList("SELECT e.published_code FROM roster_entries e JOIN rosters r ON r.id = e.roster_id "
                + "WHERE e.user_id = ? AND e.work_date = ? AND r.version > 0 AND e.published_code IS NOT NULL ORDER BY e.updated_at DESC LIMIT 1",
                String.class, uid, Date.valueOf(day));
        if (!code.isEmpty() && types.containsKey(code.get(0))) {
            Map<String, Object> t = types.get(code.get(0));
            return new Shift(code.get(0), (String) t.get("label"), (String) t.get("kind"), hm((Time) t.get("start_time")), hm((Time) t.get("end_time")),
                    "ROSTER", (String) t.get("color"));
        }
        String off = (String) user.get("weekly_off");
        if (off != null && Set.of(off.split(",")).contains(day.getDayOfWeek().name().substring(0, 3))) {
            return new Shift("OFF", "Week off", "OFF", null, null, "PROFILE", "#94A3B8");
        }
        if (user.get("shift_start") != null && user.get("shift_end") != null) {
            String s = hm((Time) user.get("shift_start"));
            String e = hm((Time) user.get("shift_end"));
            return new Shift(s + "-" + e, "Shift " + s + " - " + e, "WORK", s, e, "PROFILE", "#64748B");
        }
        return null;
    }

    private static Instant[] window(Shift s, LocalDate day) {
        if (s == null || !"WORK".equals(s.kind()) || s.start() == null) {
            return new Instant[] {day.atStartOfDay(ZONE).toInstant(), day.plusDays(1).atStartOfDay(ZONE).toInstant()};
        }
        LocalTime a = LocalTime.parse(s.start());
        LocalTime b = LocalTime.parse(s.end());
        Instant start = day.atTime(a).atZone(ZONE).toInstant();
        Instant end = (b.isAfter(a) ? day : day.plusDays(1)).atTime(b).atZone(ZONE).toInstant();
        return new Instant[] {start, end};
    }

    private static Instant floor(Instant i) {
        return Instant.ofEpochSecond(i.getEpochSecond() / (SLOT * 60L) * (SLOT * 60L));
    }

    private static String hm(Time t) {
        return t == null ? null : t.toLocalTime().toString();
    }

    private static String hm(Instant i) {
        return DateTimeFormatter.ofPattern("HH:mm").withZone(ZONE).format(i);
    }

    private static String mins(long m) {
        return m >= 60 ? (m / 60) + " h " + (m % 60) + " min" : m + " min";
    }

    private static String nz(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}

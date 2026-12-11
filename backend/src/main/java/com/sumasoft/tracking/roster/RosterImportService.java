package com.sumasoft.tracking.roster;

import com.sumasoft.tracking.auth.AccessService;
import com.sumasoft.tracking.auth.AuthenticatedUser;
import com.sumasoft.tracking.common.JsonSafe;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Step 48: the Friday roster import.
 * Reads the roster Excel file the team already uses (one sheet per month, "Agent Name" in column A, a date in each column),
 * finds each person, turns each cell into a shift code (OFF, LEAVE, UPL, OT, 08:00-17:00 ...) and writes the chosen week
 * into the roster. Then the week's results (night shifts, OT, UPL, missed shifts, late days) are worked out again.
 *
 * Where to change things later:
 *  - how a cell text becomes a code: toCode()
 *  - how "Pratik B" is matched to an employee: match()
 */
@Service
public class RosterImportService {

    private static final Pattern TIMES = Pattern.compile("(\\d{1,2})[:.](\\d{2})\\s*(?:-|to|TO)\\s*(\\d{1,2})[:.](\\d{2})");
    private static final Set<String> EMPTY = Set.of("", "-", "--", "NIL", "NA", "N/A", "NONE");
    private static final Set<String> WEEKDAYS = Set.of("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN");
    private static final long MAX_BYTES = 25L * 1024 * 1024;

    private final RosterService roster;

    public RosterImportService(RosterService roster) {
        this.roster = roster;
    }

    public record ImportCell(String date, String raw, String code, String current) {
    }

    public record ImportPerson(String sheetName, Long userId, String userName, String matchedBy, List<ImportCell> cells) {
    }

    public record Candidate(long userId, String name, String code) {
    }

    public record Preview(String fileName, List<String> sheetsUsed, List<String> allSheets, String from, String to,
                          List<ImportPerson> people, List<String> unmatched, List<String> unknownValues, List<Candidate> candidates,
                          int cells, int changes) {
    }

    public record Applied(int changed, int people, String message, RosterService.WeekResult results) {
    }

    private record Parsed(List<String> sheetsUsed, List<String> allSheets, Map<String, TreeMap<LocalDate, String>> byName) {
    }

    // ================================================================== preview and apply

    @Transactional(readOnly = true)
    public Preview preview(long projectId, MultipartFile file, String sheet, String fromText, String toText, List<String> links) {
        AuthenticatedUser me = roster.me();
        roster.requireManage(me, projectId);
        LocalDate[] range = range(fromText, toText);
        Parsed p = parse(file, sheet, range[0], range[1]);
        Map<String, Long> chosen = links(links);
        List<Candidate> candidates = candidates(projectId);
        List<ImportPerson> people = new ArrayList<>();
        List<String> unmatched = new ArrayList<>();
        Set<String> unknown = new LinkedHashSet<>();
        Map<String, String> codes = new HashMap<>();
        int cells = 0;
        int changes = 0;
        for (Map.Entry<String, TreeMap<LocalDate, String>> en : p.byName().entrySet()) {
            String[] m = match(projectId, en.getKey(), candidates, chosen);
            Long uid = m == null ? null : Long.valueOf(m[0]);
            if (uid == null) {
                unmatched.add(en.getKey());
            }
            List<ImportCell> list = new ArrayList<>();
            for (Map.Entry<LocalDate, String> c : en.getValue().entrySet()) {
                String code = codes.computeIfAbsent(c.getValue(), RosterImportService::toCode);
                if (code == null) {
                    unknown.add(c.getValue());
                }
                String current = uid == null ? null : current(projectId, uid, c.getKey());
                if (code != null && uid != null) {
                    cells++;
                    if (!code.equals(current)) {
                        changes++;
                    }
                }
                list.add(new ImportCell(c.getKey().toString(), c.getValue(), code, current));
            }
            people.add(new ImportPerson(en.getKey(), uid, m == null ? null : m[1], m == null ? null : m[2], list));
        }
        return new Preview(file.getOriginalFilename(), p.sheetsUsed(), p.allSheets(), range[0].toString(), range[1].toString(), people,
                unmatched, new ArrayList<>(unknown), candidates, cells, changes);
    }

    @Transactional
    public Applied apply(long projectId, MultipartFile file, String sheet, String fromText, String toText, List<String> links, boolean publish) {
        AuthenticatedUser me = roster.me();
        roster.requireManage(me, projectId);
        LocalDate[] range = range(fromText, toText);
        Parsed p = parse(file, sheet, range[0], range[1]);
        Map<String, Long> chosen = links(links);
        List<Candidate> candidates = candidates(projectId);
        JdbcTemplate jdbc = roster.jdbc();
        Map<YearMonth, Long> rosters = new HashMap<>();
        int changed = 0;
        Set<Long> people = new LinkedHashSet<>();
        List<String> unmatched = new ArrayList<>();
        for (Map.Entry<String, TreeMap<LocalDate, String>> en : p.byName().entrySet()) {
            String[] m = match(projectId, en.getKey(), candidates, chosen);
            if (m == null) {
                unmatched.add(en.getKey());
                continue;
            }
            long uid = Long.parseLong(m[0]);
            if (chosen.containsKey(key(en.getKey()))) {
                jdbc.update("INSERT INTO roster_name_links (project_id, sheet_name, user_id) VALUES (?, ?, ?) "
                        + "ON CONFLICT (project_id, sheet_name) DO UPDATE SET user_id = EXCLUDED.user_id", projectId, key(en.getKey()), uid);
            }
            for (Map.Entry<LocalDate, String> c : en.getValue().entrySet()) {
                String code = toCode(c.getValue());
                if (code == null) {
                    continue;
                }
                if (code.startsWith("T:")) {
                    String[] t = code.substring(2).split("-");
                    code = roster.ensureWorkType(LocalTime.parse(t[0]), LocalTime.parse(t[1]));
                }
                YearMonth ym = YearMonth.from(c.getKey());
                long rid = rosters.computeIfAbsent(ym, k -> roster.ensureRoster(projectId, k, me.userId()));
                changed += roster.upsert(rid, uid, c.getKey(), code, publish, "IMPORT", me.userId());
                people.add(uid);
            }
        }
        for (Long rid : publish ? rosters.values() : List.<Long>of()) {
            // a roster that was never published becomes visible with the imported days
            jdbc.update("UPDATE rosters SET status = 'PUBLISHED', version = 1, published_at = now(), published_by_user_id = ?, updated_at = now() "
                    + "WHERE id = ? AND version = 0", me.userId(), rid);
            jdbc.update("UPDATE rosters SET updated_at = now() WHERE id = ?", rid);
        }
        RosterService.WeekResult results = new RosterService.WeekResult(projectId, range[0].toString(), range[1].toString(),
                roster.results(projectId, range[0], range[1], null));
        StringBuilder sum = new StringBuilder();
        for (RosterService.PersonWeek w : results.people()) {
            if (sum.length() > 3500) {
                break;
            }
            sum.append(w.name()).append(": ").append(w.workShifts()).append(" shifts, ").append(w.nightShifts()).append(" nights, ")
                    .append(w.ot()).append(" OT, ").append(w.leave()).append(" leave, ").append(w.upl()).append(" UPL, ")
                    .append(w.missedShifts()).append(" missed; ");
        }
        String un = String.join(", ", unmatched);
        jdbc.update("INSERT INTO roster_imports (project_id, file_name, sheet_name, week_from, week_to, rows_read, cells_changed, unmatched, summary, "
                        + "imported_by_user_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", projectId,
                RosterService.clean(file.getOriginalFilename() == null ? "roster.xlsx" : file.getOriginalFilename(), 200),
                RosterService.clean(String.join(", ", p.sheetsUsed()), 60), Date.valueOf(range[0]), Date.valueOf(range[1]), p.byName().size(), changed,
                un.isEmpty() ? null : RosterService.clean(un, 1000), sum.toString());
        roster.audit().record("ROSTER_IMPORTED", "PROJECT", projectId, null, projectId, null,
                Map.of("from", range[0].toString(), "to", range[1].toString(), "changed", changed, "people", people.size()));
        return new Applied(changed, people.size(), changed + (changed == 1 ? " cell" : " cells") + " updated for " + people.size() + " people"
                + (publish ? " and published to the team" : " as a draft (press Publish on Make roster when ready)")
                + (unmatched.isEmpty() ? "." : ". Not imported (name not found): " + un + "."), results);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> history(long projectId) {
        AuthenticatedUser me = roster.me();
        roster.requireManage(me, projectId);
        return JsonSafe.rows(roster.jdbc().queryForList("SELECT i.id, i.file_name AS \"fileName\", i.sheet_name AS \"sheet\", i.week_from AS \"from\", i.week_to AS \"to\", "
                + "i.rows_read AS \"rows\", i.cells_changed AS \"changed\", i.unmatched, i.summary, i.imported_at AS \"at\", u.full_name AS \"by\" "
                + "FROM roster_imports i LEFT JOIN users u ON u.id = i.imported_by_user_id WHERE i.project_id = ? ORDER BY i.imported_at DESC LIMIT 60", projectId));
    }

    // ================================================================== reading the Excel file

    private Parsed parse(MultipartFile file, String sheetWanted, LocalDate from, LocalDate to) {
        if (file == null || file.isEmpty()) {
            throw RosterService.bad("Choose the roster Excel file");
        }
        if (file.getSize() > MAX_BYTES) {
            throw RosterService.bad("The file is bigger than 25 MB");
        }
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        if (!name.endsWith(".xlsx") && !name.endsWith(".xls")) {
            throw RosterService.bad("Upload the .xlsx roster file");
        }
        List<String> all = new ArrayList<>();
        List<String> used = new ArrayList<>();
        Map<String, TreeMap<LocalDate, String>> byName = new LinkedHashMap<>();
        Map<String, String> display = new HashMap<>();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(file.getBytes()))) {
            DataFormatter fmt = new DataFormatter(Locale.ENGLISH);
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                Sheet sh = wb.getSheetAt(s);
                all.add(sh.getSheetName());
                if (sheetWanted != null && !sheetWanted.isBlank() && !sh.getSheetName().trim().equalsIgnoreCase(sheetWanted.trim())) {
                    continue;
                }
                boolean any = readSheet(sh, fmt, from, to, byName, display);
                if (any) {
                    used.add(sh.getSheetName());
                }
            }
        } catch (IOException | RuntimeException e) {
            if (e instanceof org.springframework.web.server.ResponseStatusException r) {
                throw r;
            }
            throw RosterService.bad("Could not read the Excel file. Save it again as .xlsx and try once more.");
        }
        if (used.isEmpty()) {
            throw RosterService.bad("No sheet in this file has dates from " + from + " to " + to
                    + ". Check the dates, or choose the sheet by name.");
        }
        Map<String, TreeMap<LocalDate, String>> shown = new LinkedHashMap<>();
        byName.forEach((k, v) -> shown.put(display.get(k), v));
        return new Parsed(used, all, shown);
    }

    /** Reads one month sheet. Returns true when it had any date inside the range. */
    private static boolean readSheet(Sheet sh, DataFormatter fmt, LocalDate from, LocalDate to,
                                     Map<String, TreeMap<LocalDate, String>> byName, Map<String, String> display) {
        int headerRow = -1;
        Map<Integer, LocalDate> cols = new TreeMap<>();
        for (int r = sh.getFirstRowNum(); r <= Math.min(sh.getFirstRowNum() + 12, sh.getLastRowNum()); r++) {
            Row row = sh.getRow(r);
            if (row == null) {
                continue;
            }
            Map<Integer, LocalDate> found = new TreeMap<>();
            for (int c = 1; c < Math.min(row.getLastCellNum(), 60); c++) {
                LocalDate d = dateOf(row.getCell(c));
                if (d != null) {
                    found.put(c, d);
                }
            }
            if (found.size() >= 5) {
                headerRow = r;
                cols = found;
                break;
            }
        }
        if (headerRow < 0) {
            return false;
        }
        boolean inRange = false;
        for (LocalDate d : cols.values()) {
            if (!d.isBefore(from) && !d.isAfter(to)) {
                inRange = true;
                break;
            }
        }
        if (!inRange) {
            return false;
        }
        int blanks = 0;
        for (int r = headerRow + 1; r <= sh.getLastRowNum() && blanks < 3; r++) {
            Row row = sh.getRow(r);
            String name = row == null ? "" : text(row.getCell(0), fmt);
            if (name.isBlank()) {
                blanks++;
                continue;
            }
            blanks = 0;
            String up = name.trim().toUpperCase(Locale.ROOT);
            if (TIMES.matcher(up).find() || up.equals("OFF") || up.startsWith("PREFERENCE") || up.startsWith("REPORT") || up.startsWith("SR.")
                    || up.startsWith("TOTAL") || up.startsWith("COUNT")) {
                break;
            }
            if (WEEKDAYS.contains(up.length() >= 3 ? up.substring(0, 3) : up) || up.equals("AGENT NAME")) {
                continue;
            }
            String k = key(name);
            display.putIfAbsent(k, name.trim().replaceAll("\\s+", " "));
            TreeMap<LocalDate, String> cells = byName.computeIfAbsent(k, x -> new TreeMap<>());
            for (Map.Entry<Integer, LocalDate> col : cols.entrySet()) {
                LocalDate d = col.getValue();
                if (d.isBefore(from) || d.isAfter(to)) {
                    continue;
                }
                String v = text(row.getCell(col.getKey()), fmt).trim();
                if (!EMPTY.contains(v.toUpperCase(Locale.ROOT))) {
                    cells.put(d, v.length() > 40 ? v.substring(0, 40) : v);
                }
            }
        }
        return true;
    }

    private static LocalDate dateOf(Cell cell) {
        if (cell == null) {
            return null;
        }
        try {
            CellType t = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
            if (t == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
                LocalDate d = cell.getLocalDateTimeCellValue().toLocalDate();
                return d.getYear() >= 2000 && d.getYear() <= 2100 ? d : null;
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    private static String text(Cell cell, DataFormatter fmt) {
        if (cell == null) {
            return "";
        }
        try {
            if (cell.getCellType() == CellType.FORMULA) {
                return switch (cell.getCachedFormulaResultType()) {
                    case STRING -> cell.getStringCellValue();
                    case NUMERIC -> fmt.formatRawCellContents(cell.getNumericCellValue(), cell.getCellStyle().getDataFormat(),
                            cell.getCellStyle().getDataFormatString());
                    default -> "";
                };
            }
            return fmt.formatCellValue(cell);
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * Cell text -> shift code. "14:00 -23:00" -> "14:00-23:00" (or "T:14:00-23:00" when that shift type is new),
     * "OFF" -> OFF, "OFF / Leave" and "Leave" -> LEAVE, "UPL" -> UPL, "OT/ExtraShift" -> OT, "Absent" -> ABSENT.
     * Returns null when the text means nothing (it is then listed as "not understood").
     */
    static String toCode(String raw) {
        if (raw == null) {
            return null;
        }
        String u = raw.trim().toUpperCase(Locale.ROOT);
        Matcher m = TIMES.matcher(u);
        if (m.find()) {
            int h1 = Integer.parseInt(m.group(1));
            int m1 = Integer.parseInt(m.group(2));
            int h2 = Integer.parseInt(m.group(3));
            int m2 = Integer.parseInt(m.group(4));
            if (h1 > 24 || h2 > 24 || m1 > 59 || m2 > 59) {
                return null;
            }
            String code = String.format("%02d:%02d-%02d:%02d", h1 % 24, m1, h2 % 24, m2);
            return KNOWN.contains(code) ? code : "T:" + code;
        }
        if (u.contains("UPL") || u.contains("UNPAID") || u.contains("LWP")) {
            return "UPL";
        }
        if (u.contains("LEAVE") || u.equals("PL") || u.equals("SL") || u.equals("CL") || u.equals("EL")) {
            return "LEAVE";
        }
        if (u.contains("ABSENT") || u.equals("AB") || u.equals("A")) {
            return "ABSENT";
        }
        if (u.equals("OT") || u.contains("EXTRA") || u.startsWith("OT ") || u.startsWith("OT/")) {
            return "OT";
        }
        if (u.contains("HOLIDAY") || u.equals("PH")) {
            return "HOLIDAY";
        }
        if (u.equals("OFF") || u.equals("WO") || u.equals("W/O") || u.equals("WEEK OFF") || u.equals("WEEKOFF")) {
            return "OFF";
        }
        return null;
    }

    private static final Set<String> KNOWN = Set.of("06:30-15:30", "08:00-17:00", "09:00-18:00", "10:00-19:00", "14:00-23:00",
            "15:00-00:00", "21:30-06:30", "23:00-08:00");

    // ================================================================== matching names

    private List<Candidate> candidates(long projectId) {
        return roster.jdbc().query("SELECT DISTINCT u.id, u.full_name, u.employee_code FROM users u WHERE u.id IN ("
                        + "SELECT user_id FROM project_assignments WHERE project_id = ? UNION SELECT e.user_id FROM roster_entries e "
                        + "JOIN rosters r ON r.id = e.roster_id WHERE r.project_id = ?) ORDER BY u.full_name",
                (rs, i) -> new Candidate(rs.getLong("id"), rs.getString("full_name"), rs.getString("employee_code")), projectId, projectId);
    }

    /** {userId, name, how}: a link chosen now, a saved link, the exact name, or "first name + first letter of surname". */
    private String[] match(long projectId, String sheetName, List<Candidate> candidates, Map<String, Long> chosen) {
        String k = key(sheetName);
        Long id = chosen.get(k);
        String how = "chosen";
        if (id == null) {
            List<Long> saved = roster.jdbc().queryForList("SELECT user_id FROM roster_name_links WHERE project_id = ? AND sheet_name = ?",
                    Long.class, projectId, k);
            id = saved.isEmpty() ? null : saved.get(0);
            how = "saved";
        }
        if (id != null) {
            for (Candidate c : candidates) {
                if (c.userId() == id) {
                    return new String[] {String.valueOf(id), c.name(), how};
                }
            }
            List<String> n = roster.jdbc().queryForList("SELECT full_name FROM users WHERE id = ?", String.class, id);
            return n.isEmpty() ? null : new String[] {String.valueOf(id), n.get(0), how};
        }
        String[] parts = k.split(" ");
        List<Candidate> hits = new ArrayList<>();
        for (Candidate c : candidates) {
            String full = key(c.name());
            if (full.equals(k) || (c.code() != null && key(c.code()).equals(k))) {
                return new String[] {String.valueOf(c.userId()), c.name(), "exact"};
            }
            String[] fp = full.split(" ");
            if (!fp[0].equals(parts[0])) {
                continue;
            }
            if (parts.length == 1) {
                hits.add(c);
            } else if (fp.length > 1) {
                String initial = parts[parts.length - 1];
                if (fp[fp.length - 1].startsWith(initial) || fp[1].startsWith(initial)) {
                    hits.add(c);
                }
            }
        }
        return hits.size() == 1 ? new String[] {String.valueOf(hits.get(0).userId()), hits.get(0).name(), "name"} : null;
    }

    private String current(long projectId, long userId, LocalDate d) {
        List<String> r = roster.jdbc().queryForList("SELECT COALESCE(e.published_code, e.draft_code) FROM roster_entries e JOIN rosters x ON x.id = e.roster_id "
                + "WHERE x.project_id = ? AND e.user_id = ? AND e.work_date = ?", String.class, projectId, userId, Date.valueOf(d));
        return r.isEmpty() ? null : r.get(0);
    }

    private static Map<String, Long> links(List<String> links) {
        Map<String, Long> out = new HashMap<>();
        if (links == null) {
            return out;
        }
        for (String l : links) {
            int bar = l == null ? -1 : l.lastIndexOf('|');
            if (bar > 0) {
                try {
                    out.put(key(l.substring(0, bar)), Long.parseLong(l.substring(bar + 1).trim()));
                } catch (NumberFormatException ignored) {
                    // a bad link is simply not used
                }
            }
        }
        return out;
    }

    static String key(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT).replace(".", " ").replaceAll("[^a-z0-9 ]", "").trim().replaceAll("\\s+", " ");
    }

    private static LocalDate[] range(String fromText, String toText) {
        LocalDate to = toText == null || toText.isBlank() ? LocalDate.now(RosterService.ZONE) : RosterService.date(toText);
        LocalDate from = fromText == null || fromText.isBlank() ? to.minusDays(6) : RosterService.date(fromText);
        if (from.isAfter(to)) {
            throw RosterService.bad("'From' cannot be after 'To'");
        }
        if (from.plusDays(62).isBefore(to)) {
            throw RosterService.bad("Import at most 62 days at once");
        }
        return new LocalDate[] {from, to};
    }
}

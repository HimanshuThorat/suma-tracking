package com.sumasoft.tracking.roster;

import com.sumasoft.tracking.auth.AccessService;
import com.sumasoft.tracking.auth.AuthenticatedUser;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Step 49: downloads one month of a roster as Excel, in the same layout as the team's roster sheet:
 * sheet "Dec26", "Agent Name" + one date per column, a weekday row, one row per person with "08:00 - 17:00" / OFF / LEAVE ...,
 * then a count of people on each shift per day (COUNTIF) and a night shift / OT / UPL report.
 * The file can be changed in Excel and imported back (Roster > Import Excel).
 * An empty month gives a ready template with the team's names.
 */
@Service
public class RosterExcelService {

    private final RosterService roster;

    public RosterExcelService(RosterService roster) {
        this.roster = roster;
    }

    public record File(String name, byte[] bytes) {
    }

    @Transactional(readOnly = true)
    public File download(long projectId, String monthText, String which) {
        AuthenticatedUser me = roster.me();
        if (!roster.canView(me, projectId)) {
            throw AccessService.notFound("Project not found");
        }
        boolean draft = "DRAFT".equalsIgnoreCase(which) && roster.canManage(me, projectId);
        YearMonth ym = RosterService.ym(monthText);
        RosterService.RosterView view = roster.month(projectId, ym.toString());
        Map<String, Map<String, Object>> types = new HashMap<>();
        for (Map<String, Object> t : roster.jdbc().queryForList("SELECT code, label, kind, start_time, end_time, color FROM roster_shift_types")) {
            types.put((String) t.get("code"), t);
        }
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate d = ym.atDay(1); !d.isAfter(ym.atEndOfMonth()); d = d.plusDays(1)) {
            days.add(d);
        }
        String sheetName = ym.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + String.format("%02d", ym.getYear() % 100);

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet(sheetName);
            XSSFCellStyle head = style(wb, "#1F2937", true, "#FFFFFF");
            XSSFCellStyle dateStyle = style(wb, "#1F2937", true, "#FFFFFF");
            dateStyle.setDataFormat(wb.createDataFormat().getFormat("dd-mmm"));
            XSSFCellStyle plain = style(wb, null, false, null);
            XSSFCellStyle bold = style(wb, null, true, null);
            Map<String, XSSFCellStyle> shiftStyle = new HashMap<>();

            Row r0 = sh.createRow(0);
            cell(r0, 0, "Agent Name", head);
            Row r1 = sh.createRow(1);
            cell(r1, 0, "", head);
            for (int i = 0; i < days.size(); i++) {
                Cell c = r0.createCell(i + 1);
                c.setCellValue(days.get(i));
                c.setCellStyle(dateStyle);
                cell(r1, i + 1, days.get(i).getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH), head);
            }
            int row = 2;
            int firstPerson = row;
            for (RosterService.Person p : view.people()) {
                Row r = sh.createRow(row++);
                cell(r, 0, p.name(), bold);
                for (int i = 0; i < days.size(); i++) {
                    RosterService.Cell c = p.cells().get(days.get(i).toString());
                    String code = c == null ? null : (draft ? c.draft() : c.published());
                    if (code == null) {
                        cell(r, i + 1, "", plain);
                        continue;
                    }
                    Map<String, Object> t = types.get(code);
                    String text = excelText(code, t);
                    XSSFCellStyle st = shiftStyle.computeIfAbsent(code, k -> {
                        String color = t == null ? "#94A3B8" : (String) t.get("color");
                        return style(wb, color, true, light(color) ? "#1F2433" : "#FFFFFF");
                    });
                    cell(r, i + 1, text, st);
                }
            }
            int lastPerson = row - 1;
            if (view.people().isEmpty()) {
                Row r = sh.createRow(row++);
                cell(r, 0, "(add names here)", plain);
                lastPerson = row - 1;
            }

            // count of people on each work shift per day, like the team's sheet
            row++;
            List<String> workTexts = new ArrayList<>();
            for (Map<String, Object> t : roster.jdbc().queryForList("SELECT code, kind, start_time, end_time FROM roster_shift_types WHERE active AND kind = 'WORK' "
                    + "AND code <> 'OT' ORDER BY sort_order")) {
                workTexts.add(excelText((String) t.get("code"), t));
            }
            workTexts.add("OFF");
            String colLast = CellReference.convertNumToColString(days.size());
            for (String w : workTexts) {
                Row r = sh.createRow(row++);
                cell(r, 0, w, bold);
                for (int i = 0; i < days.size(); i++) {
                    String col = CellReference.convertNumToColString(i + 1);
                    Cell c = r.createCell(i + 1);
                    c.setCellFormula("COUNTIF(" + col + (firstPerson + 1) + ":" + col + (lastPerson + 1) + ",\"" + w + "\")");
                    c.setCellStyle(plain);
                }
            }

            // night shift / OT / UPL report per person
            row++;
            Row title = sh.createRow(row++);
            cell(title, 0, "Report of night shifts, OT and UPL", bold);
            Row h = sh.createRow(row++);
            String[] heads = {"Agent Name", "Night shifts", "OT", "UPL", "Leave", "Off"};
            for (int i = 0; i < heads.length; i++) {
                cell(h, i, heads[i], head);
            }
            List<String> nightTexts = new ArrayList<>();
            for (Map<String, Object> t : types.values()) {
                if ("WORK".equals(t.get("kind")) && t.get("start_time") != null && RosterService.isNight(
                        ((java.sql.Time) t.get("start_time")).toLocalTime(), ((java.sql.Time) t.get("end_time")).toLocalTime())) {
                    nightTexts.add(excelText((String) t.get("code"), t));
                }
            }
            for (int pr = firstPerson; pr <= lastPerson && !view.people().isEmpty(); pr++) {
                Row r = sh.createRow(row++);
                String range = "B" + (pr + 1) + ":" + colLast + (pr + 1);
                Cell n = r.createCell(0);
                n.setCellFormula("A" + (pr + 1));
                StringBuilder nights = new StringBuilder();
                for (String nt : nightTexts) {
                    nights.append(nights.length() == 0 ? "" : "+").append("COUNTIF(").append(range).append(",\"").append(nt).append("\")");
                }
                formula(r, 1, nights.length() == 0 ? "0" : nights.toString(), plain);
                formula(r, 2, "COUNTIF(" + range + ",\"OT\")", plain);
                formula(r, 3, "COUNTIF(" + range + ",\"UPL\")", plain);
                formula(r, 4, "COUNTIF(" + range + ",\"LEAVE\")", plain);
                formula(r, 5, "COUNTIF(" + range + ",\"OFF\")", plain);
            }

            // a small key of the shifts
            row++;
            Row k = sh.createRow(row++);
            cell(k, 0, "Shift codes you can type", bold);
            int col = 0;
            Row kr = sh.createRow(row);
            for (Map<String, Object> t : roster.jdbc().queryForList("SELECT code, label, kind, start_time, end_time, color FROM roster_shift_types "
                    + "WHERE active ORDER BY sort_order")) {
                String code = (String) t.get("code");
                String color = (String) t.get("color");
                cell(kr, col++, excelText(code, t), shiftStyle.computeIfAbsent(code, x -> style(wb, color, true, light(color) ? "#1F2433" : "#FFFFFF")));
                if (col > 12) {
                    break;
                }
            }

            sh.setColumnWidth(0, 6400);
            for (int i = 1; i <= days.size(); i++) {
                sh.setColumnWidth(i, 3600);
            }
            sh.createFreezePane(1, 2);
            wb.setForceFormulaRecalculation(true);
            wb.write(out);
            roster.audit().record("ROSTER_DOWNLOADED", "PROJECT", projectId, null, projectId, null,
                    Map.of("month", ym.toString(), "which", draft ? "DRAFT" : "PUBLISHED"));
            String safe = view.project().replaceAll("[^A-Za-z0-9]+", "-").replaceAll("(^-|-$)", "");
            return new File("roster-" + safe + "-" + sheetName + (draft ? "-draft" : "") + ".xlsx", out.toByteArray());
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not make the Excel file");
        }
    }

    /** "08:00-17:00" -> "08:00 - 17:00" (the way the team writes it); OFF, LEAVE, UPL ... stay as they are. */
    static String excelText(String code, Map<String, Object> t) {
        if (t != null && "WORK".equals(t.get("kind")) && t.get("start_time") != null && !"OT".equals(code)) {
            return ((java.sql.Time) t.get("start_time")).toLocalTime() + " - " + ((java.sql.Time) t.get("end_time")).toLocalTime();
        }
        return code;
    }

    private static void cell(Row r, int i, String v, XSSFCellStyle st) {
        Cell c = r.createCell(i);
        c.setCellValue(v);
        c.setCellStyle(st);
    }

    private static void formula(Row r, int i, String f, XSSFCellStyle st) {
        Cell c = r.createCell(i);
        c.setCellFormula(f);
        c.setCellStyle(st);
    }

    private static boolean light(String hex) {
        try {
            int n = Integer.parseInt(hex.substring(1), 16);
            double l = (0.299 * (n >> 16) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255)) / 255;
            return l > 0.62;
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static XSSFCellStyle style(XSSFWorkbook wb, String fill, boolean boldFont, String fontColor) {
        XSSFCellStyle st = wb.createCellStyle();
        if (fill != null) {
            st.setFillForegroundColor(color(fill));
            st.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        }
        XSSFFont f = wb.createFont();
        f.setBold(boldFont);
        if (fontColor != null) {
            f.setColor(color(fontColor));
        }
        st.setFont(f);
        st.setAlignment(HorizontalAlignment.CENTER);
        st.setBorderBottom(BorderStyle.THIN);
        st.setBorderTop(BorderStyle.THIN);
        st.setBorderLeft(BorderStyle.THIN);
        st.setBorderRight(BorderStyle.THIN);
        return st;
    }

    private static XSSFColor color(String hex) {
        int n = Integer.parseInt(hex.substring(1), 16);
        return new XSSFColor(new byte[] {(byte) (n >> 16), (byte) ((n >> 8) & 255), (byte) (n & 255)}, null);
    }
}

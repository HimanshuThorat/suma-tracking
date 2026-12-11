package com.sumasoft.tracking.roster;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/**
 * Step 48: Roster (shift timetable) and the Friday weekly import.
 *   GET  /api/roster/projects                               my projects (and where I am a Project Lead)
 *   GET  /api/roster/shift-types                            shift codes and colours
 *   POST /api/roster/shift-types                            add a shift type {label, kind, start, end, color}
 *   GET  /api/roster/me?month=2026-12                       my published shifts
 *   GET  /api/roster/{projectId}/{month}                    one month (lead: draft + published, team: published)
 *   PUT  /api/roster/{projectId}/{month}/cells              {cells:[{userId, date, code}]}  (lead)
 *   POST /api/roster/{projectId}/{month}/copy-previous      fill empty cells from 4 weeks earlier (lead)
 *   POST /api/roster/{projectId}/{month}/publish            {note}  (lead)
 *   POST /api/roster/{projectId}/{month}/ack                "I have seen it" (team)
 *   GET  /api/roster/{projectId}/results?from&to            weekly results
 *   POST /api/roster/{projectId}/import/preview             multipart: file, sheet, from, to, link=name|userId (lead)
 *   POST /api/roster/{projectId}/import/apply               same as preview, writes the week (lead)
 *   GET  /api/roster/{projectId}/imports                    import history (lead)
 *   GET  /api/roster/{projectId}/{month}/download?which=PUBLISHED|DRAFT   Excel in the team's roster layout
 */
@RestController
@RequestMapping("/api/roster")
public class RosterController {

    private final RosterService service;
    private final RosterImportService imports;
    private final RosterExcelService excel;

    public RosterController(RosterService service, RosterImportService imports, RosterExcelService excel) {
        this.service = service;
        this.imports = imports;
        this.excel = excel;
    }

    /** The month as an Excel file in the same layout as the team's roster sheet (it can be imported back). */
    @GetMapping("/{projectId}/{month:\\d{4}-\\d{2}}/download")
    public org.springframework.http.ResponseEntity<byte[]> download(@PathVariable long projectId, @PathVariable String month,
                                                                    @RequestParam(defaultValue = "PUBLISHED") String which) {
        RosterExcelService.File f = excel.download(projectId, month, which);
        return org.springframework.http.ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + f.name() + "\"")
                .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(org.springframework.http.MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(f.bytes());
    }

    @GetMapping("/projects")
    public List<RosterService.ProjectItem> projects() {
        return service.projects();
    }

    @GetMapping("/shift-types")
    public List<RosterService.ShiftType> shiftTypes() {
        return service.shiftTypes();
    }

    @PostMapping("/shift-types")
    public List<RosterService.ShiftType> addShiftType(@RequestBody RosterService.ShiftTypeForm form) {
        return service.addShiftType(form);
    }

    @GetMapping("/me")
    public RosterService.MyRoster mine(@RequestParam(required = false) String month) {
        return service.mine(month);
    }

    @GetMapping("/{projectId}/{month:\\d{4}-\\d{2}}")
    public RosterService.RosterView month(@PathVariable long projectId, @PathVariable String month) {
        return service.month(projectId, month);
    }

    @PutMapping("/{projectId}/{month:\\d{4}-\\d{2}}/cells")
    public Map<String, Object> cells(@PathVariable long projectId, @PathVariable String month, @RequestBody RosterService.CellsForm form) {
        return service.saveCells(projectId, month, form);
    }

    @PostMapping("/{projectId}/{month:\\d{4}-\\d{2}}/copy-previous")
    public Map<String, Object> copy(@PathVariable long projectId, @PathVariable String month) {
        return service.copyPrevious(projectId, month);
    }

    @PostMapping("/{projectId}/{month:\\d{4}-\\d{2}}/publish")
    public Map<String, Object> publish(@PathVariable long projectId, @PathVariable String month,
                                       @RequestBody(required = false) RosterService.PublishForm form) {
        return service.publish(projectId, month, form);
    }

    @PostMapping("/{projectId}/{month:\\d{4}-\\d{2}}/ack")
    public Map<String, Object> ack(@PathVariable long projectId, @PathVariable String month) {
        return service.acknowledge(projectId, month);
    }

    @GetMapping("/{projectId}/results")
    public RosterService.WeekResult results(@PathVariable long projectId, @RequestParam(required = false) String from,
                                            @RequestParam(required = false) String to) {
        return service.weekResults(projectId, from, to);
    }

    @PostMapping("/{projectId}/import/preview")
    public RosterImportService.Preview preview(@PathVariable long projectId, @RequestParam("file") MultipartFile file,
                                               @RequestParam(required = false) String sheet, @RequestParam(required = false) String from,
                                               @RequestParam(required = false) String to, @RequestParam(name = "link", required = false) List<String> links) {
        return imports.preview(projectId, file, sheet, from, to, links);
    }

    @PostMapping("/{projectId}/import/apply")
    public RosterImportService.Applied apply(@PathVariable long projectId, @RequestParam("file") MultipartFile file,
                                             @RequestParam(required = false) String sheet, @RequestParam(required = false) String from,
                                             @RequestParam(required = false) String to, @RequestParam(name = "link", required = false) List<String> links,
                                             @RequestParam(defaultValue = "true") boolean publish) {
        return imports.apply(projectId, file, sheet, from, to, links, publish);
    }

    @GetMapping("/{projectId}/imports")
    public List<Map<String, Object>> history(@PathVariable long projectId) {
        return imports.history(projectId);
    }
}

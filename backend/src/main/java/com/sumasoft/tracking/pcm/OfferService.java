package com.sumasoft.tracking.pcm;

import com.sumasoft.tracking.audit.AuditService;
import com.sumasoft.tracking.auth.AccessService;
import com.sumasoft.tracking.auth.AuthenticatedUser;
import com.sumasoft.tracking.common.JsonSafe;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.sql.Date;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Step 48: salary structures (CTC templates) and offers, inside PCM. Super Admin only.
 * The page works out the break-up (Basic, HRA, PF, gratuity, professional tax, in-hand) from a template, so the numbers
 * change as you type. This service keeps the templates and the offers.
 *
 * Where to change things later: the rule fields are explained in PcmOffers.jsx (DEFAULT_RULES and breakup()).
 */
@Service
public class OfferService {

    private static final Set<String> STATUS = Set.of("DRAFT", "OFFERED", "ACCEPTED", "DECLINED", "WITHDRAWN");

    private final AccessService access;
    private final AuditService audit;
    private final JdbcTemplate jdbc;

    public OfferService(AccessService access, AuditService audit, DataSource dataSource) {
        this.access = access;
        this.audit = audit;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    public record TemplateForm(Long id, String name, String rules, Boolean isDefault) {
    }

    public record OfferForm(Long id, String candidateName, String designation, Long projectId, Long userId, Long templateId,
                            Double annualCtc, Double monthlyInHand, String breakdown, String status, String joiningDate, String note) {
    }

    private AuthenticatedUser superAdmin() {
        AuthenticatedUser me = access.current();
        access.requireSuperAdmin(me);
        return me;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> templates() {
        superAdmin();
        return JsonSafe.rows(jdbc.queryForList("SELECT id, name, rules, is_default AS \"isDefault\", updated_at AS \"updatedAt\" FROM pcm_ctc_templates "
                + "WHERE active ORDER BY is_default DESC, lower(name)"));
    }

    @Transactional
    public List<Map<String, Object>> saveTemplate(TemplateForm f) {
        AuthenticatedUser me = superAdmin();
        String name = clean(f.name(), 80);
        if (name == null) {
            throw bad("Give the salary structure a name");
        }
        String rules = json(f.rules(), 4000, "rules");
        boolean def = Boolean.TRUE.equals(f.isDefault());
        Long dup = jdbc.queryForObject("SELECT COUNT(*) FROM pcm_ctc_templates WHERE active AND lower(name) = lower(?) AND id <> ?", Long.class,
                name, f.id() == null ? -1 : f.id());
        if (dup != null && dup > 0) {
            throw bad("A salary structure with this name already exists");
        }
        if (def) {
            jdbc.update("UPDATE pcm_ctc_templates SET is_default = FALSE WHERE is_default");
        }
        if (f.id() == null) {
            jdbc.update("INSERT INTO pcm_ctc_templates (name, rules, is_default, updated_by_user_id) VALUES (?, ?, ?, ?)", name, rules, def, me.userId());
        } else {
            int n = jdbc.update("UPDATE pcm_ctc_templates SET name = ?, rules = ?, is_default = ?, updated_at = now(), updated_by_user_id = ? "
                    + "WHERE id = ? AND active", name, rules, def, me.userId(), f.id());
            if (n == 0) {
                throw AccessService.notFound("Salary structure not found");
            }
        }
        audit.record("PCM_CTC_TEMPLATE_SAVED", "SYSTEM_SETTINGS", f.id(), null, null, null, Map.of("name", name));
        return templates();
    }

    /** Hides a template (old offers keep pointing to it). */
    @Transactional
    public List<Map<String, Object>> archiveTemplate(long id) {
        superAdmin();
        jdbc.update("UPDATE pcm_ctc_templates SET active = FALSE, is_default = FALSE, updated_at = now() WHERE id = ?", id);
        audit.record("PCM_CTC_TEMPLATE_ARCHIVED", "SYSTEM_SETTINGS", id, null, null, null, Map.of("archived", true));
        return templates();
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> offers() {
        superAdmin();
        return JsonSafe.rows(jdbc.queryForList("SELECT o.id, o.candidate_name AS \"candidateName\", o.designation, o.project_id AS \"projectId\", "
                + "p.project_name AS project, o.user_id AS \"userId\", u.full_name AS \"employee\", o.template_id AS \"templateId\", t.name AS template, "
                + "o.annual_ctc AS \"annualCtc\", o.monthly_in_hand AS \"monthlyInHand\", o.breakdown, o.status, o.joining_date AS \"joiningDate\", o.note, "
                + "o.created_at AS \"createdAt\", o.updated_at AS \"updatedAt\", c.full_name AS \"createdBy\" FROM pcm_offers o "
                + "LEFT JOIN projects p ON p.id = o.project_id LEFT JOIN users u ON u.id = o.user_id LEFT JOIN pcm_ctc_templates t ON t.id = o.template_id "
                + "LEFT JOIN users c ON c.id = o.created_by_user_id ORDER BY o.updated_at DESC LIMIT 500"));
    }

    @Transactional
    public List<Map<String, Object>> saveOffer(OfferForm f) {
        AuthenticatedUser me = superAdmin();
        String name = clean(f.candidateName(), 150);
        if (name == null) {
            throw bad("Write the candidate's name");
        }
        double ctc = f.annualCtc() == null ? 0 : f.annualCtc();
        double inHand = f.monthlyInHand() == null ? 0 : f.monthlyInHand();
        if (ctc <= 0 || ctc > 1_000_000_000) {
            throw bad("Enter the yearly CTC");
        }
        if (inHand < 0 || inHand > ctc / 12.0 + 1) {
            throw bad("The monthly in-hand cannot be more than the monthly CTC");
        }
        String status = f.status() == null ? "DRAFT" : f.status().trim().toUpperCase(Locale.ROOT);
        if (!STATUS.contains(status)) {
            throw bad("Unknown status");
        }
        String breakdown = json(f.breakdown(), 8000, "break-up");
        LocalDate join = null;
        if (f.joiningDate() != null && !f.joiningDate().isBlank()) {
            try {
                join = LocalDate.parse(f.joiningDate().trim().substring(0, 10));
            } catch (DateTimeParseException | IndexOutOfBoundsException e) {
                throw bad("Joining date must look like 2026-12-31");
            }
        }
        Object[] args = {name, clean(f.designation(), 100), f.projectId(), f.userId(), f.templateId(), Math.round(ctc * 100) / 100.0,
                Math.round(inHand * 100) / 100.0, breakdown, status, join == null ? null : Date.valueOf(join), clean(f.note(), 1000)};
        if (f.id() == null) {
            Object[] all = java.util.Arrays.copyOf(args, args.length + 1);
            all[args.length] = me.userId();
            jdbc.update("INSERT INTO pcm_offers (candidate_name, designation, project_id, user_id, template_id, annual_ctc, monthly_in_hand, breakdown, "
                    + "status, joining_date, note, created_by_user_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", all);
        } else {
            Object[] all = java.util.Arrays.copyOf(args, args.length + 1);
            all[args.length] = f.id();
            int n = jdbc.update("UPDATE pcm_offers SET candidate_name = ?, designation = ?, project_id = ?, user_id = ?, template_id = ?, annual_ctc = ?, "
                    + "monthly_in_hand = ?, breakdown = ?, status = ?, joining_date = ?, note = ?, updated_at = now() WHERE id = ?", all);
            if (n == 0) {
                throw AccessService.notFound("Offer not found");
            }
        }
        // salary amounts are not written to the audit log, only that an offer changed
        audit.record("PCM_OFFER_SAVED", "SYSTEM_SETTINGS", f.id(), null, null, null, Map.of("status", status));
        return offers();
    }

    private static String json(String v, int max, String what) {
        if (v == null || v.isBlank()) {
            return "{}";
        }
        String s = v.trim();
        if (!(s.startsWith("{") && s.endsWith("}")) || s.length() > max) {
            throw bad("The " + what + " could not be saved");
        }
        return s;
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

package com.sumasoft.tracking.common;

import java.sql.Time;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Step 48: rows read with queryForList hold java.sql.Date / Timestamp / Time.
 * This turns them into plain text ("2026-12-11", "2026-12-11T03:34:00Z", "08:00") so the page always gets the same format.
 */
public final class JsonSafe {

    private JsonSafe() {
    }

    public static Map<String, Object> row(Map<String, Object> in) {
        if (in == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        in.forEach((k, v) -> out.put(k, value(v)));
        return out;
    }

    public static List<Map<String, Object>> rows(List<Map<String, Object>> in) {
        List<Map<String, Object>> out = new ArrayList<>(in.size());
        for (Map<String, Object> m : in) {
            out.add(row(m));
        }
        return out;
    }

    public static Object value(Object v) {
        if (v instanceof Timestamp t) {
            return t.toInstant().toString();
        }
        if (v instanceof java.sql.Date d) {
            return d.toLocalDate().toString();
        }
        if (v instanceof Time t) {
            return t.toLocalTime().toString();
        }
        if (v instanceof java.time.OffsetDateTime o) {
            return o.toInstant().toString();
        }
        return v;
    }
}

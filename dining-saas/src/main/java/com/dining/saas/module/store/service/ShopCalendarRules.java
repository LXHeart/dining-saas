package com.dining.saas.module.store.service;

import com.dining.saas.module.merchant.dto.ShopResourceInput;
import com.dining.saas.module.store.entity.BusinessHour;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.*;

/** IF016 rules. No clock, database or authorization is implicit in this calculation. */
public final class ShopCalendarRules {
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final ObjectMapper JSON = new ObjectMapper();
    private ShopCalendarRules() {}

    public record Issue(String code, String path) {}
    public record Slot(String start, String end, int endDayOffset) {
        int startMinute() { return minute(start); }
        int endMinute() { return minute(end) + endDayOffset * 1440; }
    }
    public record Rule(String mode, List<Slot> slots) {
        public Rule { slots = List.copyOf(slots); }
    }
    public record Calendar(Map<Integer, Rule> weekly, Map<LocalDate, Rule> exceptions) {
        public Calendar {
            weekly = Collections.unmodifiableMap(new TreeMap<>(weekly));
            exceptions = Collections.unmodifiableMap(new TreeMap<>(exceptions));
        }
        Rule on(LocalDate date) { return exceptions.getOrDefault(date, weekly.get(date.getDayOfWeek().getValue())); }
        public ObjectNode json() {
            var n = JSON.createObjectNode().put("zone", ZONE.getId());
            var w = n.putArray("weekly");
            weekly.forEach((day, rule) -> writeRule(w.addObject().put("dayOfWeek", day), rule));
            var e = n.putArray("exceptions");
            exceptions.forEach((date, rule) -> writeRule(e.addObject().put("date", date.toString()), rule));
            return n;
        }
        public String hash() { return ShopResourceInput.sha(json().toString()); }
    }
    public record Validation(Calendar calendar, List<Issue> issues) {
        public Validation { issues = List.copyOf(issues); }
        public boolean valid() { return calendar != null && issues.isEmpty(); }
    }
    public record Evaluation(String scheduleState, String scheduleDate, Long windowStart, Long windowEnd,
                             String zone, long evaluatedAt, Long nextBoundaryAt) {}
    public record LegacyPreview(String configurationStatus, Calendar calendar, List<Issue> issues) {}
    private record Span(long start, long end, String path) {}
    private record Window(LocalDate date, Instant start, Instant end) {}

    public static Validation validate(JsonNode n) {
        List<Issue> issues = new ArrayList<>();
        if (!fields(n, Set.of("zone", "weekly", "exceptions"), "$", issues)) return new Validation(null, issues);
        if (!text(n.get("zone"), ZONE.getId())) issues.add(new Issue("ZONE", "$.zone"));
        Map<Integer, Rule> weekly = new TreeMap<>();
        Map<LocalDate, Rule> exceptions = new TreeMap<>();
        JsonNode w = n.get("weekly"), e = n.get("exceptions");
        if (w == null || !w.isArray() || w.size() != 7) issues.add(new Issue("SEVEN_DAYS_REQUIRED", "$.weekly"));
        else for (int i = 0; i < w.size(); i++) {
            JsonNode day = w.get(i); String path = "$.weekly[" + i + "]";
            Rule rule = rule(day, "dayOfWeek", path, issues);
            JsonNode key = day.get("dayOfWeek");
            if (!integer(key, 1, 7)) issues.add(new Issue("DAY_OF_WEEK", path + ".dayOfWeek"));
            else if (rule != null && weekly.putIfAbsent(key.intValue(), rule) != null) issues.add(new Issue("DUPLICATE_DAY", path));
        }
        if (e == null || !e.isArray() || e.size() > 366) issues.add(new Issue("EXCEPTIONS_LIMIT", "$.exceptions"));
        else for (int i = 0; i < e.size(); i++) {
            JsonNode day = e.get(i); String path = "$.exceptions[" + i + "]";
            Rule rule = rule(day, "date", path, issues); LocalDate date = null;
            JsonNode key = day.get("date");
            try {
                if (key == null || !key.isTextual() || !key.textValue().matches("[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}")) throw new IllegalArgumentException();
                date = LocalDate.parse(key.textValue());
            } catch (RuntimeException ex) { issues.add(new Issue("DATE", path + ".date")); }
            if (date != null && rule != null && exceptions.putIfAbsent(date, rule) != null) issues.add(new Issue("DUPLICATE_DATE", path));
        }
        if (weekly.size() != 7 && issues.isEmpty()) issues.add(new Issue("SEVEN_DAYS_REQUIRED", "$.weekly"));
        if (!issues.isEmpty()) return new Validation(null, issues);
        Calendar calendar = new Calendar(weekly, exceptions);
        // Nine days cover every weekly adjacency, including Sunday -> Monday.
        List<Span> week = new ArrayList<>();
        for (int day = 0; day < 9; day++) addSpans(week, weekly.get(day % 7 + 1), day * 1440L, "$.weekly[day=" + (day % 7 + 1) + "]");
        overlaps(week, issues);
        // Every pair affected by an exception is within D-1/D/D+1. Use effective rules.
        for (LocalDate date : exceptions.keySet()) {
            List<Span> around = new ArrayList<>();
            for (int day = -1; day <= 1; day++) {
                LocalDate d = date.plusDays(day);
                addSpans(around, calendar.on(d), day * 1440L, "$.date[" + d + "]");
            }
            overlaps(around, issues);
        }
        return new Validation(issues.isEmpty() ? calendar : null, issues.stream().distinct().toList());
    }

    private static Rule rule(JsonNode n, String key, String path, List<Issue> issues) {
        if (!fields(n, Set.of(key, "mode", "slots"), path, issues)) return null;
        JsonNode mode = n.get("mode"), slots = n.get("slots");
        if (mode == null || !mode.isTextual() || !Set.of("CLOSED", "SLOTS", "ALL_DAY").contains(mode.textValue())) {
            issues.add(new Issue("MODE", path + ".mode")); return null;
        }
        if (slots == null || !slots.isArray() || (mode.textValue().equals("SLOTS") ? slots.isEmpty() || slots.size() > 8 : !slots.isEmpty())) {
            issues.add(new Issue("SLOTS_COUNT", path + ".slots")); return null;
        }
        List<Slot> result = new ArrayList<>();
        for (int i = 0; i < slots.size(); i++) {
            JsonNode s = slots.get(i); String p = path + ".slots[" + i + "]";
            if (!fields(s, Set.of("start", "end", "endDayOffset"), p, issues)) continue;
            if (!time(s.get("start")) || !time(s.get("end")) || !integer(s.get("endDayOffset"), 0, 1)) {
                issues.add(new Issue("SLOT_FORMAT", p)); continue;
            }
            Slot slot = new Slot(s.get("start").textValue(), s.get("end").textValue(), s.get("endDayOffset").intValue());
            int length = slot.endMinute() - slot.startMinute();
            if (length <= 0 || length > 1440) issues.add(new Issue("SLOT_DURATION", p));
            else result.add(slot);
        }
        result.sort(Comparator.comparingInt(Slot::startMinute).thenComparingInt(Slot::endMinute));
        return new Rule(mode.textValue(), result);
    }

    /** A validated calendar only. Callers must distinguish missing and invalid persisted facts. */
    public static Evaluation evaluate(Calendar calendar, Instant at) {
        Objects.requireNonNull(at);
        if (calendar == null) return empty("UNCONFIGURED", at);
        LocalDate today;
        try { today = at.atZone(ZONE).toLocalDate(); }
        catch (DateTimeException ex) { return empty("INVALID", at); }
        if (today.getYear() < 1000 || today.getYear() > 9999) return empty("INVALID", at);
        Window hit = null;
        for (int offset = -1; offset <= 0; offset++) for (Window window : windows(calendar, today.plusDays(offset))) {
            if (!at.isBefore(window.start()) && at.isBefore(window.end())) {
                if (hit != null) return empty("INVALID", at);
                hit = window;
            }
        }
        Set<LocalDate> dates = new TreeSet<>();
        for (int offset = -1; offset <= 8; offset++) dates.add(today.plusDays(offset));
        for (LocalDate date : calendar.exceptions().keySet()) for (int offset = -1; offset <= 1; offset++) dates.add(date.plusDays(offset));
        Instant next = null;
        for (LocalDate date : dates) for (Window window : windows(calendar, date)) for (Instant boundary : List.of(window.start(), window.end())) {
            if (boundary.isAfter(at) && (next == null || boundary.isBefore(next))) next = boundary;
        }
        String state = hit != null ? "OPEN" : calendar.on(today).mode().equals("CLOSED") ? "CLOSED" : "OUTSIDE_HOURS";
        return new Evaluation(state, hit == null ? null : hit.date().toString(), hit == null ? null : hit.start().toEpochMilli(),
                hit == null ? null : hit.end().toEpochMilli(), ZONE.getId(), at.toEpochMilli(), next == null ? null : next.toEpochMilli());
    }

    public static Evaluation empty(String state, Instant at) { return new Evaluation(state, null, null, null, ZONE.getId(), at.toEpochMilli(), null); }

    /** Read-only conversion. Missing or malformed legacy data never becomes all-day service. */
    public static LegacyPreview legacy(List<BusinessHour> hours) {
        if (hours == null || hours.isEmpty()) return new LegacyPreview("UNCONFIGURED", null, List.of());
        List<Issue> issues = new ArrayList<>(); List<BusinessHour> active = new ArrayList<>();
        for (int i = 0; i < hours.size(); i++) {
            var h = hours.get(i); String path = "$.legacyHours[" + i + "]";
            if (h == null || h.getStatus() == null || (h.getStatus() != 0 && h.getStatus() != 1)) { issues.add(new Issue("LEGACY_STATUS", path)); continue; }
            if (h.getStatus() == 0) continue;
            if (h.getDayType() == null || h.getDayType() < 1 || h.getDayType() > 9 || !time(h.getOpenTime()) || !time(h.getCloseTime()) || h.getOpenTime().equals(h.getCloseTime())) issues.add(new Issue("LEGACY_RULE", path));
            else active.add(h);
        }
        if (!issues.isEmpty()) return new LegacyPreview("INVALID", null, List.copyOf(issues));
        if (active.isEmpty()) return new LegacyPreview("UNCONFIGURED", null, List.of());
        Map<Integer, Rule> week = new TreeMap<>();
        for (int day = 1; day <= 7; day++) {
            int d = day; var specific = active.stream().filter(h -> h.getDayType() == d).toList();
            var selected = specific.isEmpty() ? active.stream().filter(h -> h.getDayType() == (d <= 5 ? 8 : 9)).toList() : specific;
            var slots = selected.stream().map(h -> new Slot(h.getOpenTime(), h.getCloseTime(), h.getCloseTime().compareTo(h.getOpenTime()) < 0 ? 1 : 0)).toList();
            week.put(day, new Rule(slots.isEmpty() ? "CLOSED" : "SLOTS", slots));
        }
        Validation v = validate(new Calendar(week, Map.of()).json());
        return new LegacyPreview(v.valid() ? "ACTIVE" : "INVALID", v.calendar(), v.issues());
    }

    private static List<Window> windows(Calendar calendar, LocalDate date) {
        List<Window> result = new ArrayList<>();
        for (Slot s : effectiveSlots(calendar.on(date))) result.add(new Window(date,
                date.atTime(LocalTime.parse(s.start())).atZone(ZONE).toInstant(),
                date.plusDays(s.endDayOffset()).atTime(LocalTime.parse(s.end())).atZone(ZONE).toInstant()));
        return result;
    }
    private static void addSpans(List<Span> result, Rule rule, long base, String path) {
        for (Slot s : effectiveSlots(rule)) result.add(new Span(base + s.startMinute(), base + s.endMinute(), path));
    }
    private static List<Slot> effectiveSlots(Rule rule) { return rule.mode().equals("ALL_DAY") ? List.of(new Slot("00:00", "00:00", 1)) : rule.slots(); }
    private static void overlaps(List<Span> spans, List<Issue> issues) {
        spans.sort(Comparator.comparingLong(Span::start).thenComparingLong(Span::end));
        long end = Long.MIN_VALUE;
        for (Span span : spans) { if (span.start() < end) issues.add(new Issue("OVERLAP", span.path())); end = Math.max(end, span.end()); }
    }
    private static void writeRule(ObjectNode n, Rule rule) {
        n.put("mode", rule.mode()); var slots = n.putArray("slots");
        rule.slots().forEach(s -> slots.addObject().put("start", s.start()).put("end", s.end()).put("endDayOffset", s.endDayOffset()));
    }
    private static boolean fields(JsonNode n, Set<String> allowed, String path, List<Issue> issues) {
        if (n == null || !n.isObject()) { issues.add(new Issue("OBJECT", path)); return false; }
        n.fieldNames().forEachRemaining(k -> { if (!allowed.contains(k)) issues.add(new Issue("UNKNOWN_FIELD", path + "." + k)); });
        return true;
    }
    private static boolean integer(JsonNode n, int min, int max) { return n != null && n.isIntegralNumber() && n.canConvertToInt() && n.intValue() >= min && n.intValue() <= max; }
    private static boolean text(JsonNode n, String value) { return n != null && n.isTextual() && n.textValue().equals(value); }
    private static boolean time(JsonNode n) { return n != null && n.isTextual() && time(n.textValue()); }
    private static boolean time(String s) { return s != null && s.matches("([01][0-9]|2[0-3]):[0-5][0-9]"); }
    private static int minute(String s) { return Integer.parseInt(s.substring(0, 2)) * 60 + Integer.parseInt(s.substring(3, 5)); }
}

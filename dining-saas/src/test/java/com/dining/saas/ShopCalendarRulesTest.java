package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.ShopCalendarInput;
import com.dining.saas.module.store.entity.BusinessHour;
import com.dining.saas.module.store.service.ShopCalendarRules;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ShopCalendarRulesTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private ObjectNode closed() {
        var n = JSON.createObjectNode().put("zone", "Asia/Shanghai"); var w = n.putArray("weekly");
        for (int day = 1; day <= 7; day++) w.addObject().put("dayOfWeek", day).put("mode", "CLOSED").putArray("slots");
        n.putArray("exceptions"); return n;
    }
    private ObjectNode day(ObjectNode n, int day) { return (ObjectNode)n.get("weekly").get(day - 1); }
    private ObjectNode exception(ObjectNode n, String date, String mode) { var e = ((ArrayNode)n.get("exceptions")).addObject().put("date", date).put("mode", mode); e.putArray("slots"); return e; }
    private void slot(ObjectNode rule, String start, String end, int offset) { rule.put("mode", "SLOTS"); ((ArrayNode)rule.get("slots")).addObject().put("start", start).put("end", end).put("endDayOffset", offset); }
    private ShopCalendarRules.Calendar valid(ObjectNode n) { var v = ShopCalendarRules.validate(n); assertTrue(v.valid(), () -> v.issues().toString()); return v.calendar(); }
    private Instant at(String local) { return LocalDateTime.parse(local).atZone(ShopCalendarRules.ZONE).toInstant(); }
    private ShopCalendarRules.Evaluation eval(ObjectNode n, String local) { return ShopCalendarRules.evaluate(valid(n), at(local)); }
    private ObjectNode request(ObjectNode calendar, boolean preview) {
        var n = JSON.createObjectNode().put("contractVersion", 1).put("expectedResourceVersion", "2").put("expectedCalendarVersion", "0");
        if (!preview) n.put("requestId", "cal-1").put("reason", " explicit rules "); n.set("calendar", calendar); return n;
    }

    @ParameterizedTest @CsvSource({
            "2026-11-09T21:59:59,OUTSIDE_HOURS,none", "2026-11-09T22:00:00,OPEN,2026-11-09",
            "2026-11-10T00:00:00,OPEN,2026-11-09", "2026-11-10T01:59:59,OPEN,2026-11-09", "2026-11-10T02:00:00,CLOSED,none"})
    void crossNightKeepsPriorScheduleOnExceptionClosed(String time, String state, String schedule) {
        var n = closed(); slot(day(n, 1), "22:00", "02:00", 1); exception(n, "2026-11-10", "CLOSED");
        var e = eval(n, time); assertEquals(state, e.scheduleState()); assertEquals(schedule.equals("none") ? null : schedule, e.scheduleDate());
        if (state.equals("OPEN")) { assertEquals(at("2026-11-09T22:00:00").toEpochMilli(), e.windowStart()); assertEquals(at("2026-11-10T02:00:00").toEpochMilli(), e.windowEnd()); }
        else { assertNull(e.windowStart()); assertNull(e.windowEnd()); }
        assertTrue(e.nextBoundaryAt() > e.evaluatedAt());
    }
    @Test void sundayWrapAndTouchingIntervalsChangeOriginExactlyAtBoundary() {
        var n = closed(); slot(day(n, 7), "22:00", "02:00", 1); slot(day(n, 1), "02:00", "06:00", 0);
        var before = eval(n, "2026-11-09T01:59:59"); var edge = eval(n, "2026-11-09T02:00:00");
        assertEquals("2026-11-08", before.scheduleDate()); assertEquals("2026-11-09", edge.scheduleDate());
        assertEquals(at("2026-11-09T06:00:00").toEpochMilli(), edge.nextBoundaryAt());
        assertEquals("OUTSIDE_HOURS", eval(n, "2026-11-09T06:00:00").scheduleState());
    }
    @Test void fullDayUsesExplicitModeAndTwentyFourHourSlotIsAlsoValid() {
        var n = closed(); for (int d = 1; d <= 7; d++) day(n, d).put("mode", "ALL_DAY");
        var e = eval(n, "2026-11-09T00:00:00"); assertEquals("OPEN", e.scheduleState()); assertEquals("2026-11-09", e.scheduleDate());
        assertEquals(at("2026-11-10T00:00:00").toEpochMilli(), e.nextBoundaryAt());
        n = closed(); slot(day(n, 1), "09:30", "09:30", 1);
        assertEquals("OPEN", eval(n, "2026-11-10T09:29:59").scheduleState()); assertEquals("CLOSED", eval(n, "2026-11-10T09:30:00").scheduleState());
    }
    @ParameterizedTest @ValueSource(strings={"same-day", "weekly-tail", "sunday-tail", "exception-before", "exception-after", "exceptions-adjacent", "all-day-tail"})
    void effectiveOverlapsAreRejected(String kind) {
        var n = closed();
        switch (kind) {
            case "same-day" -> { slot(day(n, 1), "09:00", "12:00", 0); slot(day(n, 1), "11:00", "13:00", 0); }
            case "weekly-tail" -> { slot(day(n, 1), "22:00", "02:00", 1); slot(day(n, 2), "01:00", "03:00", 0); }
            case "sunday-tail" -> { slot(day(n, 7), "22:00", "02:00", 1); slot(day(n, 1), "01:00", "03:00", 0); }
            case "exception-before" -> { slot(day(n, 1), "22:00", "02:00", 1); slot(exception(n, "2026-11-10", "SLOTS"), "01:00", "03:00", 0); }
            case "exception-after" -> { slot(exception(n, "2026-11-09", "SLOTS"), "22:00", "02:00", 1); slot(day(n, 2), "01:00", "03:00", 0); }
            case "exceptions-adjacent" -> { slot(exception(n, "2026-11-09", "SLOTS"), "22:00", "02:00", 1); slot(exception(n, "2026-11-10", "SLOTS"), "01:00", "03:00", 0); }
            case "all-day-tail" -> { day(n, 2).put("mode", "ALL_DAY"); slot(day(n, 1), "22:00", "02:00", 1); }
        }
        var v = ShopCalendarRules.validate(n); assertFalse(v.valid()); assertNull(v.calendar()); assertTrue(v.issues().stream().anyMatch(i -> i.code().equals("OVERLAP")));
    }
    @Test void exceptionReplacesWeeklyRuleAndRemovalRestoresIt() {
        var n = closed(); slot(day(n, 1), "09:00", "12:00", 0); slot(exception(n, "2026-11-09", "SLOTS"), "13:00", "15:00", 0);
        assertEquals("OUTSIDE_HOURS", eval(n, "2026-11-09T10:00:00").scheduleState()); assertEquals("OPEN", eval(n, "2026-11-09T14:00:00").scheduleState());
        ((ArrayNode)n.get("exceptions")).removeAll(); assertEquals("OPEN", eval(n, "2026-11-09T10:00:00").scheduleState());
    }
    @Test void farFutureExceptionContributesNextBoundaryAndAllClosedReturnsNull() {
        var n = closed(); assertNull(eval(n, "2026-11-09T10:00:00").nextBoundaryAt());
        exception(n, "2028-02-29", "ALL_DAY"); assertEquals(at("2028-02-29T00:00:00").toEpochMilli(), eval(n, "2026-11-09T10:00:00").nextBoundaryAt());
        exception(n, "1000-01-01", "ALL_DAY"); exception(n, "9999-12-31", "ALL_DAY"); valid(n);
    }
    @Test void outOfSupportedPreviewYearIsControlledInvalid() {
        var c = valid(closed()); for (long time : new long[]{Long.MIN_VALUE, Long.MAX_VALUE}) {
            var e = ShopCalendarRules.evaluate(c, Instant.ofEpochMilli(time)); assertEquals("INVALID", e.scheduleState()); assertNull(e.windowStart());
        }
        assertEquals("UNCONFIGURED", ShopCalendarRules.evaluate(null, Instant.EPOCH).scheduleState());
    }
    @ParameterizedTest @ValueSource(strings={"missing-day", "duplicate-day", "unknown-field", "wrong-zone", "invalid-date", "duplicate-date", "year-zero", "long-year", "float-day", "boolean-day", "null-rule", "float-offset", "bad-time", "zero-length", "over-24h", "reverse-offset0", "closed-with-slot", "all-day-with-slot", "empty-slots", "nine-slots", "missing-exceptions", "too-many-exceptions", "null-slot", "slot-extra"})
    void malformedCalendarHasIssuesAndNoUsablePartialCalendar(String kind) {
        var n = closed();
        switch (kind) {
            case "missing-day" -> ((ArrayNode)n.get("weekly")).remove(0);
            case "duplicate-day" -> day(n, 2).put("dayOfWeek", 1);
            case "unknown-field" -> day(n, 1).put("tenantId", "5");
            case "wrong-zone" -> n.put("zone", "UTC");
            case "invalid-date" -> exception(n, "2026-02-29", "CLOSED");
            case "duplicate-date" -> { exception(n, "2028-02-29", "CLOSED"); exception(n, "2028-02-29", "ALL_DAY"); }
            case "year-zero" -> exception(n, "0000-01-01", "CLOSED");
            case "long-year" -> exception(n, "+10000-01-01", "CLOSED");
            case "float-day" -> day(n, 1).put("dayOfWeek", 1.0);
            case "boolean-day" -> day(n, 1).put("dayOfWeek", true);
            case "null-rule" -> ((ArrayNode)n.get("weekly")).set(0, NullNode.instance);
            case "float-offset" -> { slot(day(n, 1), "09:00", "10:00", 0); ((ObjectNode)day(n, 1).get("slots").get(0)).put("endDayOffset", 0.0); }
            case "bad-time" -> slot(day(n, 1), "9:00", "10:00", 0);
            case "zero-length" -> slot(day(n, 1), "09:00", "09:00", 0);
            case "over-24h" -> slot(day(n, 1), "09:00", "10:00", 1);
            case "reverse-offset0" -> slot(day(n, 1), "22:00", "02:00", 0);
            case "closed-with-slot", "all-day-with-slot" -> { slot(day(n, 1), "09:00", "10:00", 0); day(n, 1).put("mode", kind.equals("closed-with-slot") ? "CLOSED" : "ALL_DAY"); }
            case "empty-slots" -> day(n, 1).put("mode", "SLOTS");
            case "nine-slots" -> { for(int i=0;i<9;i++) slot(day(n, 1), "09:00", "10:00", 0); }
            case "missing-exceptions" -> n.remove("exceptions");
            case "too-many-exceptions" -> { for(int i=0;i<367;i++) exception(n, LocalDate.of(2026,1,1).plusDays(i).toString(), "CLOSED"); }
            case "null-slot" -> { day(n, 1).put("mode", "SLOTS"); ((ArrayNode)day(n, 1).get("slots")).addNull(); }
            case "slot-extra" -> { slot(day(n, 1), "09:00", "10:00", 0); ((ObjectNode)day(n, 1).get("slots").get(0)).put("forceOpen", true); }
        }
        var v = ShopCalendarRules.validate(n); assertFalse(v.valid()); assertFalse(v.issues().isEmpty()); assertNull(v.calendar());
    }
    @Test void canonicalArrayReorderingRetainsIntentButChangingActorShopOrVersionDoesNot() {
        var n = closed(); slot(day(n, 1), "13:00", "15:00", 0); slot(day(n, 1), "09:00", "12:00", 0);
        exception(n, "2027-01-02", "ALL_DAY"); exception(n, "2027-01-01", "ALL_DAY");
        var first = ShopCalendarInput.parse(request(n, false).toString(), false, "cal-1");
        var reversed = n.deepCopy(); var w = ((ArrayNode)reversed.get("weekly")); List<JsonNode> list = new ArrayList<>(); w.forEach(list::add); Collections.reverse(list); w.removeAll(); list.forEach(w::add);
        var second = ShopCalendarInput.parse(request(reversed, false).toString(), false, null);
        assertEquals(first.hash(1,2,3), second.hash(1,2,3)); assertEquals(first.validation().calendar().hash(), second.validation().calendar().hash());
        assertNotEquals(first.hash(1,2,3), second.hash(1,4,3)); assertNotEquals(first.hash(1,2,3), second.hash(1,2,4));
        var changed = request(n, false).put("expectedCalendarVersion", "1"); assertNotEquals(first.hash(1,2,3), ShopCalendarInput.parse(changed.toString(), false, null).hash(1,2,3));
    }
    @ParameterizedTest @ValueSource(strings={"duplicate-key", "trailing", "float-version", "unknown-envelope", "header", "utf8-limit", "string-at"})
    void strictEnvelopeRejectsAmbiguousOrOversizedInput(String kind) {
        var n = request(closed(), kind.equals("string-at")); String raw = n.toString(); String header = null;
        switch(kind) {
            case "duplicate-key" -> raw=raw.replace("\"zone\":\"Asia/Shanghai\"", "\"zone\":\"UTC\",\"zone\":\"Asia/Shanghai\"");
            case "trailing" -> raw += " {}";
            case "float-version" -> raw=n.put("contractVersion", 1.0).toString();
            case "unknown-envelope" -> raw=n.put("tenantId", "1").toString();
            case "header" -> header="other";
            case "utf8-limit" -> raw=n.put("reason", "中".repeat(44000)).toString();
            case "string-at" -> raw=n.put("at", "0").toString();
        }
        String body=raw, h=header; assertThrows(BizException.class, () -> ShopCalendarInput.parse(body, kind.equals("string-at"), h));
    }
    @Test void previewInvalidRulesReturnsIssuesButCannotBeHashedOrSaved() {
        var n=closed(); slot(day(n,1), "09:00", "09:00", 0);
        var p=ShopCalendarInput.parse(request(n,true).toString(),true,null); assertFalse(p.validation().valid());
        assertThrows(BizException.class,()->p.hash(1,2,3)); assertThrows(BizException.class,()->ShopCalendarInput.parse(request(n,false).toString(),false,null));
    }
    private BusinessHour hour(int d, String start, String end, int status) { var h=new BusinessHour(); h.setDayType(d);h.setOpenTime(start);h.setCloseTime(end);h.setStatus(status);return h; }
    @Test void legacySpecificWeekdayOverridesTemplateWithoutMutatingRows() {
        var template=hour(8,"09:00","12:00",1);var monday=hour(1,"22:00","02:00",1);
        var p=ShopCalendarRules.legacy(List.of(template,monday));assertEquals("ACTIVE",p.configurationStatus());
        assertEquals("OUTSIDE_HOURS",ShopCalendarRules.evaluate(p.calendar(),at("2026-11-09T10:00:00")).scheduleState());
        assertEquals("OPEN",ShopCalendarRules.evaluate(p.calendar(),at("2026-11-10T01:00:00")).scheduleState());
        assertEquals("09:00",template.getOpenTime());assertEquals(8,template.getDayType());assertTrue(p.calendar().exceptions().isEmpty());
    }
    @Test void legacyEmptyInactiveDirtyAndConflictingRowsNeverBecomeAllDay() {
        assertEquals("UNCONFIGURED",ShopCalendarRules.legacy(List.of()).configurationStatus());
        assertEquals("UNCONFIGURED",ShopCalendarRules.legacy(List.of(hour(1,"09:00","12:00",0))).configurationStatus());
        for(var rows:List.of(List.of(hour(1,"09:00","09:00",1)),List.of(hour(1,"x","12:00",1)),List.of(hour(1,"09:00","12:00",7)),List.of(hour(1,"09:00","12:00",1),hour(1,"11:00","13:00",1)))) {
            var p=ShopCalendarRules.legacy(rows);assertEquals("INVALID",p.configurationStatus());assertNull(p.calendar());
        }
    }
}

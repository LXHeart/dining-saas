package com.dining.saas;

import com.dining.saas.module.store.entity.BusinessHour;
import com.dining.saas.module.store.service.BusinessHourMatcher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 营业时段匹配（M09 isOpenNow 的计算内核）—— 纯函数测试，不碰数据库。
 *
 * <p>重点钉死两件最容易做错的事：
 * <ol>
 *   <li><b>跨夜时段回退</b>：21:00–02:00 的店，凌晨 1 点必须判定营业（看昨天的行）；</li>
 *   <li><b>具体星期优先于工作日/周末模板</b>：周三单独配置不能被"工作日"模板掩盖。</li>
 * </ol>
 */
@DisplayName("营业时段匹配（同日 / 跨夜回退 / 星期优先）")
class BusinessHourMatcherTest {

    private static final LocalDate WEDNESDAY = LocalDate.of(2026, 10, 14);   // 周三
    private static final LocalDate THURSDAY = WEDNESDAY.plusDays(1);

    private BusinessHour hour(int dayType, String open, String close) {
        BusinessHour h = new BusinessHour();
        h.setId(1L);
        h.setDayType(dayType);
        h.setOpenTime(open);
        h.setCloseTime(close);
        h.setStatus(1);
        return h;
    }

    @Test
    @DisplayName("同日时段：开店点到打烊点之间营业，边界含开不含关")
    void sameDayWindow() {
        List<BusinessHour> hours = List.of(hour(8, "10:30", "14:00"));

        assertTrue(BusinessHourMatcher.isOpenNow(hours, WEDNESDAY, LocalTime.of(10, 30)));
        assertTrue(BusinessHourMatcher.isOpenNow(hours, WEDNESDAY, LocalTime.of(13, 59)));
        assertFalse(BusinessHourMatcher.isOpenNow(hours, WEDNESDAY, LocalTime.of(14, 0)), "打烊点即关门");
        assertFalse(BusinessHourMatcher.isOpenNow(hours, WEDNESDAY, LocalTime.of(9, 0)));
    }

    @Test
    @DisplayName("跨夜时段：当晚过开店点营业；凌晨段回退到昨天的行")
    void overnightFallsBackToYesterday() {
        List<BusinessHour> hours = List.of(hour(8, "21:00", "02:00"));

        // 周三 23:30 —— 今天的跨夜行，过开店点
        assertTrue(BusinessHourMatcher.isOpenNow(hours, WEDNESDAY, LocalTime.of(23, 30)));
        // 周四 01:00 —— 周三那段的尾巴，必须回退看昨天
        assertTrue(BusinessHourMatcher.isOpenNow(hours, THURSDAY, LocalTime.of(1, 0)));
        // 周四 02:30 —— 已过打烊点
        assertFalse(BusinessHourMatcher.isOpenNow(hours, THURSDAY, LocalTime.of(2, 30)));
        // 周三 20:00 —— 还没开店
        assertFalse(BusinessHourMatcher.isOpenNow(hours, WEDNESDAY, LocalTime.of(20, 0)));
    }

    @Test
    @DisplayName("具体星期优先：周三单独配置时无视工作日模板")
    void specificDayBeatsTemplate() {
        List<BusinessHour> hours = List.of(
                hour(8, "10:00", "14:00"),      // 工作日模板：午市
                hour(3, "10:00", "22:00"));     // 周三特别：全天

        assertTrue(BusinessHourMatcher.isOpenNow(hours, WEDNESDAY, LocalTime.of(20, 0)),
                "周三 20:00 应命中周三专属行，而不是被工作日模板挡掉");
        assertFalse(BusinessHourMatcher.isOpenNow(hours, THURSDAY, LocalTime.of(20, 0)),
                "周四没有具体行，回落工作日模板 → 晚上不营业");
    }

    @Test
    @DisplayName("周末模板：周六命中 day_type=9")
    void weekendTemplate() {
        List<BusinessHour> hours = List.of(
                hour(8, "10:30", "14:00"),
                hour(9, "10:30", "21:30"));

        LocalDate saturday = LocalDate.of(2026, 10, 17);
        assertTrue(BusinessHourMatcher.isOpenNow(hours, saturday, LocalTime.of(20, 0)));
        assertFalse(BusinessHourMatcher.isOpenNow(hours, saturday, LocalTime.of(22, 0)));
    }

    @Test
    @DisplayName("没有配置任何时段 → 不营业（与人工开关独立，由前端分别展示）")
    void noHoursMeansClosed() {
        assertFalse(BusinessHourMatcher.isOpenNow(List.of(), WEDNESDAY, LocalTime.NOON));
        assertFalse(BusinessHourMatcher.isOpenNow(null, WEDNESDAY, LocalTime.NOON));
    }
}

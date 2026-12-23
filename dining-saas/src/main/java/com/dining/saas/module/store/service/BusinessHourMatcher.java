package com.dining.saas.module.store.service;

import com.dining.saas.module.store.entity.BusinessHour;
import lombok.extern.slf4j.Slf4j;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 营业时段匹配（M09 isOpenNow）—— 纯函数，不碰数据库，方便用固定时刻做断言。
 *
 * <p>三条规则（DDL 注释 + 分册 02 推导）：
 * <ol>
 *   <li><b>具体星期优先</b>：今天有 1–7 的具体行就用它们；没有才回落到
 *       工作日(8)/周末(9)模板 —— 门店可以"周三特别营业"而不动整周模板；</li>
 *   <li><b>同日时段</b>：{@code open <= t < close} 命中即营业；</li>
 *   <li><b>跨夜时段</b>（{@code close < open}，如 21:00–02:00）：过开店点即营业，
 *       凌晨段属于<b>前一天</b>的时段尾巴 —— 必须回退到昨天的适用行判断，"
 *       凌晨 1 点显示打烊、店里坐满人"就是漏了这步。</li>
 * </ol>
 *
 * <p>没有任何适用行 → 不营业。{@code isOpenNow} 只反映时段计算结果，
 * 与人工开关 {@code shop.business_status}（临时打烊）互相独立，由前端分别展示。
 */
@Slf4j
public final class BusinessHourMatcher {

    private BusinessHourMatcher() {
    }

    /** date + time 拆开传，测试可以指定"周三 23:30"这类时刻 */
    public static boolean isOpenNow(List<BusinessHour> hours, LocalDate date, LocalTime time) {
        if (hours == null || hours.isEmpty()) {
            return false;
        }

        // 今天的适用行：过了开店点就算营业（跨夜段的凌晨尾巴交给昨天）
        for (BusinessHour h : applicable(hours, date)) {
            LocalTime[] span = parse(h);
            if (span == null) {
                continue;
            }
            if (isSameDay(span)) {
                if (!time.isBefore(span[0]) && time.isBefore(span[1])) {
                    return true;
                }
            } else {
                if (!time.isBefore(span[0])) {
                    return true;
                }
            }
        }

        // 昨天的跨夜尾巴：现在还没到它的打烊点，就仍在营业
        for (BusinessHour h : applicable(hours, date.minusDays(1))) {
            LocalTime[] span = parse(h);
            if (span == null || isSameDay(span)) {
                continue;
            }
            if (time.isBefore(span[1])) {
                return true;
            }
        }
        return false;
    }

    /** close >= open 视为同日时段；相等是零长度区间（视为打烊） */
    private static boolean isSameDay(LocalTime[] span) {
        return span[1].compareTo(span[0]) >= 0;
    }

    /**
     * 某天生效的时段行：具体星期（1–7）优先，没有才用工作日(8)/周末(9)模板。
     */
    private static List<BusinessHour> applicable(List<BusinessHour> hours, LocalDate date) {
        int dow = date.getDayOfWeek().getValue();   // DayOfWeek：MONDAY=1 … SUNDAY=7，与 DDL 对齐
        boolean weekend = date.getDayOfWeek() == DayOfWeek.SATURDAY
                || date.getDayOfWeek() == DayOfWeek.SUNDAY;
        int template = weekend ? 9 : 8;

        List<BusinessHour> specific = new ArrayList<>();
        List<BusinessHour> templated = new ArrayList<>();
        for (BusinessHour h : hours) {
            if (h.getDayType() == null) {
                continue;
            }
            if (h.getDayType() == dow) {
                specific.add(h);
            } else if (h.getDayType() == template) {
                templated.add(h);
            }
        }
        return specific.isEmpty() ? templated : specific;
    }

    /** HH:mm 解析；脏数据不该把整个门店页打挂，跳过该行 */
    private static LocalTime[] parse(BusinessHour h) {
        try {
            return new LocalTime[]{LocalTime.parse(h.getOpenTime()), LocalTime.parse(h.getCloseTime())};
        } catch (RuntimeException e) {
            log.warn("business_hour 非法时段，忽略：id={}, open={}, close={}",
                    h.getId(), h.getOpenTime(), h.getCloseTime());
            return null;
        }
    }
}

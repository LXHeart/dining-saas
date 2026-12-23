package com.dining.saas;

import com.dining.saas.module.order.engine.DiscountAllocator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 优惠分摊（纯函数）—— 分摊规则错了，退款一定错。
 *
 * <p>两条规则各测一遍：
 * <ol>
 *   <li>会员价优惠<b>只归产生它的那一行</b>；</li>
 *   <li>剩下的（券 / 付费卡）按<b>会员价之后</b>的应付额占比摊，尾差补最后一行。</li>
 * </ol>
 */
@DisplayName("优惠分摊到行（会员价归属 / 剩余按应付额占比 / 尾差）")
class DiscountAllocatorTest {

    private static DiscountAllocator.Line line(long origin, long memberDiscount) {
        return new DiscountAllocator.Line(origin, memberDiscount);
    }

    private static DiscountAllocator.Line combo(long origin) {
        return new DiscountAllocator.Line(origin, 0, true);
    }

    private static long sum(long[] a) {
        long s = 0;
        for (long v : a) {
            s += v;
        }
        return s;
    }

    @Test
    @DisplayName("会员价优惠只归产生它的那一行 —— 不能摊到没有会员价的菜上")
    void memberDiscountBelongsToItsOwnLine() {
        // A：50 → 40（会员价省 10 元）；B：30 元，无会员价
        long[] out = DiscountAllocator.allocate(
                List.of(line(5000, 1000), line(3000, 0)), 1000);

        assertArrayEquals(new long[]{1000, 0}, out,
                "退 B 时应退满 30 元；把会员价摊到 B 上会只退 26.25 元");
    }

    @Test
    @DisplayName("券按会员价之后的应付额占比摊，不是按原价")
    void couponSplitsByAmountAfterMemberPrice() {
        // A：50 → 40（会员价 10 元），另有一张 20 元券
        // 会员价后 A 应付 40、B 应付 30，券按 40:30 分 = 1142 / 858
        long[] out = DiscountAllocator.allocate(
                List.of(line(5000, 1000), line(3000, 0)), 1000 + 2000);

        assertEquals(3000L, sum(out), "合计必须恰好等于整单优惠");
        assertEquals(1000 + 1142, out[0]);
        assertEquals(858, out[1]);
        // 按原价占比会算成 A 1875 / B 1125 —— 让已经打折的 A 多背了优惠
        assertNotEquals(1125, out[1], "按原价分摊是错的：券是在会员价之后生效的");
    }

    @Test
    @DisplayName("尾差补最后一行，合计必须与整单优惠严格相等")
    void remainderGoesToLastLine() {
        // 三行等额，100 分优惠无法整除：33 / 33 / 34
        long[] out = DiscountAllocator.allocate(
                List.of(line(1000, 0), line(1000, 0), line(1000, 0)), 100);

        assertArrayEquals(new long[]{33, 33, 34}, out);
        assertEquals(100L, sum(out), "差 1 分不补，日结对账会天天告警");
    }

    @Test
    @DisplayName("券不能摊到套餐行 —— 套餐不可叠加券")
    void couponNeverLandsOnComboLine() {
        // 单品 30 元 + 套餐 88 元，一张 10 元券：券只能落在那道单品上
        long[] out = DiscountAllocator.allocate(
                List.of(line(3000, 0), combo(8800)), 1000);

        assertEquals(1000L, sum(out), "合计必须恰好等于整单优惠");
        assertEquals(1000L, out[0]);
        assertEquals(0L, out[1], "套餐不背券 —— 套餐已是特价，再打折就是双重让利");
    }

    @Test
    @DisplayName("券超过单品行能承受的额度时，多出来的部分不凭空消失")
    void couponOverflowIsSpilledToRemainingLines() {
        // 单品只有 5 元，券是 10 元：这一行最多只能背 5 元，剩下 5 元要落到别处
        long[] out = DiscountAllocator.allocate(
                List.of(line(500, 0), combo(8800)), 1000);

        assertEquals(500L, out[0], "不能超过这一行剩下的钱");
        assertEquals(1000L, sum(out),
                "差额必须继续找有空间的行落下去 —— 少掉一分，各行应付额之和就对不上实付");
    }

    @Test
    @DisplayName("单行：整单优惠全部落在这行上")
    void singleLineTakesAll() {
        assertArrayEquals(new long[]{1500},
                DiscountAllocator.allocate(List.of(line(5000, 1000)), 1500));
    }

    @Test
    @DisplayName("没有优惠时不摊")
    void noDiscountNoAllocation() {
        assertArrayEquals(new long[]{0, 0},
                DiscountAllocator.allocate(List.of(line(5000, 1000), line(3000, 0)), 0));
        assertTrue(DiscountAllocator.allocate(List.of(), 500).length == 0);
    }

    @Test
    @DisplayName("整单优惠被封顶时按比例缩减，绝不摊出负数")
    void cappedDiscountShrinks() {
        // 会员价算出 1000，但整单优惠被封顶到 600
        long[] out = DiscountAllocator.allocate(
                List.of(line(5000, 1000), line(3000, 0)), 600);

        assertEquals(600L, sum(out));
        for (long v : out) {
            assertTrue(v >= 0, "不能摊出负数");
        }
    }

    @Test
    @DisplayName("任何一行的优惠都不超过它的原价")
    void neverExceedsLineOrigin() {
        long[] out = DiscountAllocator.allocate(
                List.of(line(1000, 0), line(1000, 0)), 5000);

        for (int i = 0; i < out.length; i++) {
            assertTrue(out[i] <= 1000, "第 " + i + " 行摊超了");
        }
    }
}

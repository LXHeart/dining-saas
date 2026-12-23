package com.dining.saas;

import com.dining.saas.module.order.engine.SettlementEngine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 结算引擎 —— 纯函数测试，不需要数据库。
 *
 * <p>这里锁死的是<b>钱的算术</b>：顺序、上限、守恒。
 * 任何一条挂了，都意味着顾客会被多扣或少扣钱。
 */
@DisplayName("结算引擎")
class SettlementEngineTest {

    private static SettlementEngine.Item item(long price, Long vip, boolean combo, int qty) {
        return new SettlementEngine.Item(1L, "测试菜品", qty, price, vip, combo);
    }

    private static SettlementEngine.Options baseOpts() {
        return new SettlementEngine.Options(
                true,   // member
                0, 0,   // 券、卡
                0, 0,   // 积分余额、使用积分
                1,      // 1 积分 = 1 分钱
                20,     // 上限 20%
                0, 0,   // 储值本金、赠送金
                false);
    }

    @Test
    @DisplayName("无优惠时：实付 = 原价，且金额守恒")
    void plainOrder() {
        var r = SettlementEngine.settle(List.of(item(5000L, null, false, 2)), baseOpts());

        assertEquals(10000L, r.originAmount());
        assertEquals(0L, r.discountAmount());
        assertEquals(10000L, r.wxpayAmount());
        assertEquals(10000L, r.payAmount());
        assertConserved(r);
    }

    @Test
    @DisplayName("会员价生效，且套餐不叠加会员价")
    void memberPriceButNotForCombo() {
        var opts = baseOpts();
        var r = SettlementEngine.settle(List.of(
                item(5000L, 4000L, false, 1),   // 单品：1000 优惠
                item(8000L, 6000L, true, 1)),   // 套餐：即使传了会员价也不打折
                opts);

        assertEquals(13000L, r.originAmount());
        assertEquals(1000L, r.discountAmount(), "只有单品享受会员价，套餐不叠加");
        assertEquals(12000L, r.wxpayAmount());
        assertConserved(r);
    }

    @Test
    @DisplayName("积分抵现不得超过 20%")
    void pointDeductCappedAt20Percent() {
        // 应付 10000，20% 上限 = 2000；想用 5000 积分（1积分=1分）→ 只能用 2000
        var opts = new SettlementEngine.Options(true, 0, 0,
                100000L, 5000L, 1, 20, 0, 0, false);

        var r = SettlementEngine.settle(List.of(item(10000L, null, false, 1)), opts);

        assertEquals(2000L, r.pointAmount(), "积分抵现必须被 20% 上限截断");
        assertEquals(8000L, r.wxpayAmount());
        assertTrue(r.notes().stream().anyMatch(n -> n.contains("20%")), "应当给出提示");
        assertConserved(r);
    }

    @Test
    @DisplayName("积分不足时按可用积分抵扣，而不是报错")
    void pointDeductLimitedByBalance() {
        var opts = new SettlementEngine.Options(true, 0, 0,
                300L, 5000L, 1, 20, 0, 0, false);

        var r = SettlementEngine.settle(List.of(item(10000L, null, false, 1)), opts);

        assertEquals(300L, r.pointAmount(), "余额只有 300 积分，只能抵 300");
        assertTrue(r.notes().stream().anyMatch(n -> n.contains("积分不足")));
        assertConserved(r);
    }

    @Test
    @DisplayName("积分抵现必须在储值之前：积分上限按【扣除优惠后、未扣储值】的金额算")
    void pointBeforeStored() {
        // 原价 10000，无其他优惠 → 积分上限 2000
        // 若顺序反了（先储值后积分），基数会变成 4000，上限就变成 800 —— 明显不同
        var opts = new SettlementEngine.Options(true, 0, 0,
                100000L, 100000L, 1, 20,
                0, 0, false);

        var r = SettlementEngine.settle(List.of(item(10000L, null, false, 1)), opts);
        assertEquals(2000L, r.pointAmount(), "基数必须是 10000 而不是扣完储值后的金额");
    }

    @Test
    @DisplayName("储值：先扣本金，再扣赠送金")
    void storedPrincipalBeforeGift() {
        var opts = new SettlementEngine.Options(true, 0, 0,
                0, 0, 1, 20,
                3000L,  // 本金
                5000L,  // 赠送金
                true);

        var r = SettlementEngine.settle(List.of(item(10000L, null, false, 1)), opts);

        assertEquals(3000L, r.storedPrincipalAmount(), "本金先用完");
        assertEquals(5000L, r.storedGiftAmount(), "本金不够再用赠送金");
        assertEquals(2000L, r.wxpayAmount(), "剩下 2000 走微信");
        assertConserved(r);
    }

    @Test
    @DisplayName("组合支付：积分 + 储值 + 微信 三者相加必须等于应付")
    void combinedPayment() {
        var opts = new SettlementEngine.Options(true, 0, 0,
                100000L, 100000L, 1, 20,
                4000L, 1000L, true);

        var r = SettlementEngine.settle(List.of(item(10000L, null, false, 1)), opts);

        assertEquals(2000L, r.pointAmount());
        assertEquals(4000L, r.storedPrincipalAmount());
        assertEquals(1000L, r.storedGiftAmount());
        assertEquals(3000L, r.wxpayAmount());
        assertEquals(10000L, r.payAmount());
        assertConserved(r);
    }

    @Test
    @DisplayName("优惠超过原价时必须封顶，不能出现负数")
    void discountCannotExceedOrigin() {
        var opts = new SettlementEngine.Options(true,
                999999L,  // 券面额远超原价
                0, 0, 0, 1, 20, 0, 0, false);

        var r = SettlementEngine.settle(List.of(item(5000L, null, false, 1)), opts);

        assertEquals(5000L, r.discountAmount(), "抵扣最多等于原价");
        assertEquals(0L, r.wxpayAmount());
        assertEquals(0L, r.payAmount());
        assertTrue(r.notes().stream().anyMatch(n -> n.contains("封顶")));
        assertConserved(r);
    }

    @Test
    @DisplayName("非会员：不享会员价、不能用积分和储值")
    void nonMemberGetsNothing() {
        var opts = new SettlementEngine.Options(false, 0, 0,
                100000L, 100000L, 1, 20, 10000L, 10000L, true);

        var r = SettlementEngine.settle(List.of(item(5000L, 3000L, false, 1)), opts);

        assertEquals(0L, r.discountAmount());
        assertEquals(0L, r.pointAmount());
        assertEquals(0L, r.storedPrincipalAmount());
        assertEquals(5000L, r.wxpayAmount());
        assertConserved(r);
    }

    @Test
    @DisplayName("积分上限口径：预览与下单必须算出同一个数")
    void maxPointUsableIsConsistent() {
        long payable = 10000L;
        long max = SettlementEngine.maxPointUsable(payable, 20, 1);
        assertEquals(2000L, max);

        // 用它作为 usePoint 传给 settle，得到的抵扣额应当正好等于上限
        var opts = new SettlementEngine.Options(true, 0, 0, 100000L, max, 1, 20, 0, 0, false);
        var r = SettlementEngine.settle(List.of(item(payable, null, false, 1)), opts);
        assertEquals(2000L, r.pointAmount());
    }

    @Test
    void integerPointsLeaveRemainderForExternalPayment() {
        var r = SettlementEngine.settle(List.of(item(103L, null, false, 1)),
                new SettlementEngine.Options(true, 0, 0, 99, 99, 3, 20, 0, 0, false));
        assertEquals(6, r.pointUsed());
        assertEquals(18, r.pointAmount());
        assertEquals(85, r.wxpayAmount());
        assertConserved(r);
    }

    @Test
    void negativeStoredBalancesAreNotCollectedThroughNewOrder() {
        for (long[] balance : new long[][]{{-100, 20}, {20, -100}, {-100, -100}}) {
            var r = SettlementEngine.settle(List.of(item(100L, null, false, 1)),
                    new SettlementEngine.Options(true, 0, 0, -2, 5, 3, 20, balance[0], balance[1], true));
            assertEquals(0, r.pointAmount());
            assertEquals(Math.max(0, balance[0]), r.storedPrincipalAmount());
            assertEquals(Math.max(0, balance[1]), r.storedGiftAmount());
            assertConserved(r);
        }
    }

    @Test
    void zeroCapAndLargePointRequestRemainConserved() {
        var r = SettlementEngine.settle(List.of(item(Long.MAX_VALUE, null, false, 1)),
                new SettlementEngine.Options(true, 0, 0, Long.MAX_VALUE, Long.MAX_VALUE,
                        Integer.MAX_VALUE, 0, 0, 0, false));
        assertEquals(0, r.pointUsed());
        assertConserved(r);
        assertThrows(RuntimeException.class, () -> SettlementEngine.settle(
                List.of(item(Long.MAX_VALUE, null, false, 2)), baseOpts()));
    }

    /**
     * 金额守恒：原价 - 优惠 = 积分 + 储值本金 + 赠送金 + 微信。
     * 这条恒等式挂了，账就平不了。
     */
    private void assertConserved(SettlementEngine.Result r) {
        assertEquals(r.originAmount() - r.discountAmount(),
                r.pointAmount() + r.storedPrincipalAmount() + r.storedGiftAmount() + r.wxpayAmount(),
                "金额不守恒：优惠后金额必须正好等于各渠道之和");
        assertEquals(
                r.pointAmount() + r.storedPrincipalAmount() + r.storedGiftAmount() + r.wxpayAmount(),
                r.payAmount());
        assertTrue(r.originAmount() >= 0 && r.payAmount() >= 0, "不允许出现负数");
    }
}

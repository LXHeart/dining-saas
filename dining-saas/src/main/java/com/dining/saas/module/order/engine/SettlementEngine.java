package com.dining.saas.module.order.engine;

import com.dining.saas.common.MoneyMath;

import java.util.ArrayList;
import java.util.List;

/**
 * 结算引擎 —— <b>全系统最容易出错的地方，所以做成纯函数</b>。
 *
 * <p>结算顺序不可调换（方案第 6 章）：
 * <pre>
 *   会员价 → 优惠券(限1张) → 付费卡(限1张) → 积分抵现(≤20%) → 储值 → 微信支付剩余
 * </pre>
 *
 * <p><b>为什么必须是纯函数</b>：
 * 结算预览（{@code /mini/cart/preview}）与真实下单（{@code /mini/order/create}）
 * 必须调用同一份逻辑。分成两套实现的那一天，就是"前端显示 ¥88、实际扣 ¥92"的那一天。
 *
 * <p>四条铁律：
 * <ol>
 *   <li><b>积分抵现必须在储值之前</b> —— 顺序反了，积分上限会按错误的基数计算；</li>
 *   <li>积分抵现不超过 {@code maxDeductPercent}（默认 20%）；</li>
 *   <li><b>套餐不叠加会员价</b>（combo 的行直接跳过会员价）；</li>
 *   <li>储值先扣本金、再扣赠送金 —— 退款时要能分别退回。</li>
 * </ol>
 *
 * <p>金额单位一律为<b>分</b>。
 */
public final class SettlementEngine {

    private SettlementEngine() {
    }

    /** 结算行。价格已在调用前按菜品/规格解析好，这里只做算术 */
    public record Item(Long dishId,
                       String dishName,
                       Integer qty,
                       /** 单价（分，含规格加价） */
                       Long unitPrice,
                       /** 会员价（分）；套餐必须为 null */
                       Long vipPrice,
                       /** 是否套餐行 */
                       boolean combo) {
    }

    /** 可用额度与规则 */
    public record Options(
            /** 是否会员（非会员不享会员价、不能用积分储值） */
            boolean member,
            /** 优惠券抵扣（分）；套餐不可叠加券，由调用方保证传入 0 */
            long couponDiscount,
            /** 付费卡权益抵扣（分） */
            long cardDiscount,
            /** 积分余额 */
            long pointBalance,
            /** 本次想用多少积分 */
            long usePoint,
            /** 1 积分抵多少分钱 */
            int pointValue,
            /** 积分抵现上限百分比，如 20 */
            int maxDeductPercent,
            /** 储值本金余额（分） */
            long storedPrincipal,
            /** 储值赠送金余额（分） */
            long storedGift,
            /** 是否使用储值 */
            boolean useStored) {
    }

    /** 优惠明细：逐项记录来源，这是退款能算对的唯一依据 */
    public record DiscountLine(String source, long amount) {
    }

    /** 结算结果 */
    public record Result(long originAmount,
                         long discountAmount,
                         long pointAmount,
                         long pointUsed,
                         long storedPrincipalAmount,
                         long storedGiftAmount,
                         long wxpayAmount,
                         long payAmount,
                         /** 积分别超了、余额不够时的说明 */
                         List<String> notes,
                         List<DiscountLine> lines) {
    }

    public static Result settle(List<Item> items, Options opt) {
        List<String> notes = new ArrayList<>();
        List<DiscountLine> lines = new ArrayList<>();

        /* ---------- 0. 入参兜底：入口层已校验过，这里 fail-fast 防静默错账 ---------- */
        for (Item it : items) {
            if (it.qty() == null || it.qty() <= 0) {
                throw new IllegalArgumentException("结算行数量非法: " + it.dishId()
                        + " qty=" + it.qty());
            }
            if (it.unitPrice() == null || it.unitPrice() < 0) {
                throw new IllegalArgumentException("结算行单价非法: " + it.dishId()
                        + " unitPrice=" + it.unitPrice());
            }
        }

        /* ---------- 1. 原价 ---------- */
        long origin = 0;
        long memberDiscount = 0;
        for (Item it : items) {
            long line = MoneyMath.floorRatio(it.unitPrice(), it.qty(), 1);
            origin = MoneyMath.add(origin, line);

            // 套餐不叠加会员价：套餐已是特价，再打折就是双重让利
            if (opt.member() && !it.combo() && it.vipPrice() != null && it.vipPrice() > 0
                    && it.vipPrice() < it.unitPrice()) {
                long cut = MoneyMath.floorRatio(it.unitPrice() - it.vipPrice(), it.qty(), 1);
                memberDiscount = MoneyMath.add(memberDiscount, cut);
            }
        }
        if (memberDiscount > 0) {
            lines.add(new DiscountLine("会员价", memberDiscount));
        }

        /* ---------- 2. 优惠券（限 1 张） ---------- */
        long coupon = Math.min(Math.max(0, opt.couponDiscount()), origin - memberDiscount);

        /* ---------- 3. 付费卡权益（限 1 张） ---------- */
        long card = Math.min(Math.max(0, opt.cardDiscount()), origin - memberDiscount - coupon);
        long totalDiscount = MoneyMath.add(memberDiscount, coupon, card);
        if (coupon != opt.couponDiscount() || card != opt.cardDiscount()) {
            notes.add("优惠金额超过原价，已按原价封顶");
        }
        if (coupon > 0) {
            lines.add(new DiscountLine("优惠券", coupon));
        }
        if (card > 0) {
            lines.add(new DiscountLine("付费卡权益", card));
        }

        long payable = origin - totalDiscount;

        /* ---------- 4. 积分抵现（≤ maxDeductPercent），必须在储值之前 ---------- */
        long pointUsed = 0;
        long pointAmount = 0;
        if (opt.member() && opt.usePoint() > 0 && opt.pointValue() > 0) {
            long usable = maxPointUsable(payable, opt.maxDeductPercent(), opt.pointValue());
            pointUsed = Math.min(Math.min(opt.usePoint(), Math.max(0, opt.pointBalance())), usable);
            pointAmount = MoneyMath.floorRatio(pointUsed, opt.pointValue(), 1);
            if (opt.usePoint() > Math.max(0, opt.pointBalance())) {
                notes.add("积分不足，已按可用积分抵扣");
            }
            if (opt.usePoint() > usable) {
                notes.add("积分抵现不得超过应付金额的 " + opt.maxDeductPercent() + "%");
            }
            if (pointAmount > 0) lines.add(new DiscountLine("积分抵现", pointAmount));
        }
        payable -= pointAmount;

        /* ---------- 5. 储值：先本金后赠送金 ---------- */
        long storedPrincipal = 0;
        long storedGift = 0;
        if (opt.member() && opt.useStored()) {
            storedPrincipal = Math.min(Math.max(0, opt.storedPrincipal()), payable);
            payable -= storedPrincipal;

            storedGift = Math.min(Math.max(0, opt.storedGift()), payable);
            payable -= storedGift;

            if ((opt.storedPrincipal() > 0 || opt.storedGift() > 0)
                    && storedPrincipal + storedGift == 0 && payable > 0) {
                notes.add("储值余额不足，剩余部分需用微信支付");
            }
        }

        /* ---------- 6. 剩余走微信 ---------- */
        long wxpay = Math.max(0, payable);

        long payAmount = MoneyMath.add(pointAmount, storedPrincipal, storedGift, wxpay);
        if (payAmount != origin - totalDiscount) throw new IllegalStateException("结算渠道金额不守恒");

        return new Result(origin, totalDiscount, pointAmount, pointUsed, storedPrincipal, storedGift,
                wxpay, payAmount, notes, lines);
    }

    /**
     * 计算本单最多能用多少积分（供前端展示上限）。
     * 与 {@link #settle} 用的是同一个 20% 口径，避免前后端算出来不一样。
     */
    public static long maxPointUsable(long payableAfterDiscount, int maxDeductPercent, int pointValue) {
        if (pointValue <= 0) {
            return 0;
        }
        long cap = MoneyMath.floorRatio(payableAfterDiscount, Math.max(0, Math.min(20, maxDeductPercent)), 100);
        return cap / pointValue;
    }
}

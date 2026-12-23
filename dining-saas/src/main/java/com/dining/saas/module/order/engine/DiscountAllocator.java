package com.dining.saas.module.order.engine;

import java.math.BigInteger;
import java.util.List;

/**
 * 优惠分摊到行 —— 纯函数，与 {@link SettlementEngine} 同性质。
 *
 * <p><b>为什么要单独抽出来：分摊规则错了，退款一定错。</b>
 * 退一道菜退多少钱，看的是 {@code order_item.payable_amount}。
 * 分摊规则有偏差，顾客或商户总有一方吃亏，而且很难被发现。
 *
 * <p>两步走，顺序不能反：
 * <ol>
 *   <li><b>会员价优惠只归产生它的那一行</b> —— 会员价是「这道菜便宜了 10 块」，
 *       不是「这单便宜了 10 块」。把它摊到没有会员价的菜上，
 *       退那道菜时就会少退钱（顾客买了一份 30 元的凉拌黄瓜，退的时候只退 26.25）；</li>
 *   <li><b>剩下的（券 / 付费卡）才按行分摊</b>，基数是<b>会员价之后的应付额</b>，
 *       不是原价 —— 券是在会员价之后生效的（结算顺序见 {@link SettlementEngine}），
 *       按原价分摊会让已经打折的行多背优惠。</li>
 * </ol>
 *
 * <p>尾差补最后一行：整除丢掉的分币不补，多笔之后日结对账天天告警。
 */
public final class DiscountAllocator {

    private DiscountAllocator() {
    }

    /** 一行的分摊输入 */
    public record Line(
            /** 行原价（分） */
            long originAmount,
            /** 该行自己产生的会员价优惠（分）；套餐行与非会员价行填 0 */
            long memberDiscount,
            /**
             * 是否套餐行（父行）。
             *
             * <p>旧 {@link #allocate} 入口默认排除套餐；正式券分摊使用
             * {@link #allocateCoupon} 的评估资格，尊重模板 {@code exclude_combo=0}。
             */
            boolean combo) {

        /** 非套餐行的便捷构造 */
        public Line(long originAmount, long memberDiscount) {
            this(originAmount, memberDiscount, false);
        }
    }

    /**
     * 本期正式下单：会员优惠归原行，券只分给本次评估允许的行。
     * 付费卡入口关闭，不能将其他优惠混入 couponDiscount。资格缺失、额度超出适用行
     * 等不一致输入直接拒绝；不得为了凑整单合计把券摊到范围外。
     */
    public static long[] allocateCoupon(List<Line> lines, List<Boolean> eligibleLines, long couponDiscount) {
        if (couponDiscount < 0 || eligibleLines.size() != lines.size()) {
            throw new IllegalArgumentException("券分摊金额或行资格无效");
        }
        long[] out = new long[lines.size()];
        long[] base = new long[lines.size()];
        long couponBase = 0;
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            if (line.originAmount() < 0 || line.memberDiscount() < 0
                    || line.memberDiscount() > line.originAmount() || eligibleLines.get(i) == null) {
                throw new IllegalArgumentException("券分摊行金额或资格无效");
            }
            out[i] = line.memberDiscount();
            if (eligibleLines.get(i)) {
                base[i] = line.originAmount() - line.memberDiscount();
                couponBase = Math.addExact(couponBase, base[i]);
            }
        }
        if (couponDiscount > couponBase) throw new IllegalArgumentException("券抵扣超过适用行应付金额");
        if (couponDiscount == 0) return out;

        long allocated = 0;
        long[] couponPart = new long[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            if (base[i] == 0) continue;
            couponPart[i] = BigInteger.valueOf(couponDiscount).multiply(BigInteger.valueOf(base[i]))
                    .divide(BigInteger.valueOf(couponBase)).longValueExact();
            allocated = Math.addExact(allocated, couponPart[i]);
        }
        // 尾差由最后适用行承担；其容量不足时向前补到仍有容量的适用行。
        for (int i = lines.size() - 1; i >= 0 && allocated < couponDiscount; i--) {
            long add = Math.min(couponDiscount - allocated, base[i] - couponPart[i]);
            couponPart[i] += add;
            allocated += add;
        }
        for (int i = 0; i < lines.size(); i++) out[i] = Math.addExact(out[i], couponPart[i]);
        return out;
    }

    /**
     * 兼容旧的无作用范围算术入口。正式券下单必须调用 {@link #allocateCoupon}。
     *
     * @param lines         按行顺序传入（最后一行承担尾差）
     * @param totalDiscount 整单优惠合计（分），必须 = 会员价优惠 + 券 + 付费卡
     * @return 每行应摊的优惠额，与入参顺序一一对应
     */
    public static long[] allocate(List<Line> lines, long totalDiscount) {
        int n = lines.size();
        long[] out = new long[n];
        if (n == 0 || totalDiscount <= 0) {
            return out;
        }

        /* ---------- 1. 会员价：只归产生它的行 ---------- */
        long fixed = 0;
        long[] base = new long[n];
        long baseTotal = 0;
        for (int i = 0; i < n; i++) {
            Line l = lines.get(i);
            long md = Math.min(Math.max(l.memberDiscount(), 0), l.originAmount());
            out[i] = md;
            fixed += md;
            base[i] = l.originAmount() - md;      // 会员价之后的应付额
            baseTotal += base[i];
        }

        /* ---------- 2. 剩余（券 / 付费卡）按会员价后的应付额占比摊 ---------- */
        long rest = totalDiscount - fixed;
        if (rest <= 0) {
            // 整单优惠被封顶（比如券把整单减到 0）时会出现，此时会员价已经用满
            if (rest < 0) {
                // 会员价算出来比整单优惠还多：按比例缩减，保证合计恰好等于整单优惠
                shrink(out, totalDiscount);
            }
            return out;
        }
        if (baseTotal <= 0) {
            // 所有行都被会员价减到 0 了，剩下的优惠没有落点 —— 全补到最后一行
            out[n - 1] += rest;
            return out;
        }

        /* ---------- 2.1 券只落在非套餐行（套餐不可叠加券） ---------- */
        boolean[] eligible = new boolean[n];
        long couponBase = 0;
        int lastEligible = -1;
        for (int i = 0; i < n; i++) {
            eligible[i] = !lines.get(i).combo() && base[i] > 0;
            if (eligible[i]) {
                couponBase += base[i];
                lastEligible = i;
            }
        }
        if (lastEligible < 0) {
            // 整单全是套餐 —— 这张券本不该被核销（结算引擎应先拒绝），
            // 这里回退到全部行兜底，宁可让优惠落下去也不能凭空消失（那会让各行应付额之和对不上实付）
            for (int i = 0; i < n; i++) {
                eligible[i] = base[i] > 0;
                if (eligible[i]) {
                    couponBase += base[i];
                    lastEligible = i;
                }
            }
        }

        long[] couponPart = new long[n];
        long allocated = 0;
        for (int i = 0; i < n; i++) {
            if (!eligible[i]) {
                continue;
            }
            long d = (i == lastEligible)
                    ? rest - allocated                    // 尾差补最后一个可摊的行
                    : rest * base[i] / couponBase;
            d = Math.min(Math.max(d, 0), base[i]);        // 不能超过这一行剩下的钱
            couponPart[i] = d;
            allocated += d;
        }

        // 兜底：可摊行的额度不够时（比如单品只有 5 元、券是 10 元），
        // 剩下的部分必须继续找有空间的行落下去 —— 凭空少掉一分，
        // 各行应付额之和就对不上整单实付，退款会跟着算错。
        // 顺序：先非套餐行，再套餐行。
        for (int pass = 0; pass < 2 && allocated < rest; pass++) {
            for (int i = 0; i < n && allocated < rest; i++) {
                if (lines.get(i).combo() != (pass == 1)) {
                    continue;
                }
                long room = base[i] - couponPart[i];
                if (room <= 0) {
                    continue;
                }
                long add = Math.min(rest - allocated, room);
                couponPart[i] += add;
                allocated += add;
            }
        }

        for (int i = 0; i < n; i++) {
            out[i] += couponPart[i];
        }
        return out;
    }

    /** 按比例缩减到目标总额，尾差同样落在最后一行 */
    private static void shrink(long[] out, long target) {
        long sum = 0;
        for (long v : out) {
            sum += v;
        }
        if (sum <= 0) {
            return;
        }
        long allocated = 0;
        for (int i = 0; i < out.length; i++) {
            long d = (i == out.length - 1)
                    ? target - allocated
                    : target * out[i] / sum;
            allocated += d;
            out[i] = d;
        }
    }
}

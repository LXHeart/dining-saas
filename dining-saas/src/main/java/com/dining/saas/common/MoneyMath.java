package com.dining.saas.common;

import java.math.BigInteger;

/** 金额加法与比例计算：中间乘积不得绕回 long，所有舍入向下取整。 */
public final class MoneyMath {
    private MoneyMath() { }

    public static long add(long... amounts) {
        try {
            long sum = 0;
            for (long amount : amounts) {
                if (amount < 0) throw new ArithmeticException("negative amount");
                sum = Math.addExact(sum, amount);
            }
            return sum;
        } catch (ArithmeticException e) {
            throw new BizException(ResultCode.PARAM_ERROR, "金额超出允许范围");
        }
    }

    public static long floorRatio(long amount, long numerator, long denominator) {
        if (amount < 0 || numerator < 0 || denominator <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "金额比例参数无效");
        }
        try {
            return BigInteger.valueOf(amount).multiply(BigInteger.valueOf(numerator))
                    .divide(BigInteger.valueOf(denominator)).longValueExact();
        } catch (ArithmeticException e) {
            throw new BizException(ResultCode.PARAM_ERROR, "金额超出允许范围");
        }
    }
}

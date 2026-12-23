package com.dining.saas.security;

import com.dining.saas.common.BizException;
import com.dining.saas.common.ResultCode;
import java.util.Set;
import java.util.TreeSet;

/** Immutable server-resolved scope. An empty set never means ALL. */
public record ShopScope(Mode mode, Set<Long> shopIds, long authorizationVersion) {
    public enum Mode { ALL, SET, NONE }
    public ShopScope {
        shopIds=shopIds==null?Set.of():Set.copyOf(new TreeSet<>(shopIds));
        if(mode==null) mode=Mode.NONE;
        if(mode==Mode.SET && shopIds.isEmpty()) mode=Mode.NONE;
        if(mode!=Mode.SET) shopIds=Set.of();
    }
    public boolean allows(Long shopId) {return shopId!=null && (mode==Mode.ALL || mode==Mode.SET && shopIds.contains(shopId));}
    public boolean covers(ShopScope target) {
        return mode==Mode.ALL || target.mode==Mode.NONE || mode==Mode.SET && target.mode==Mode.SET && shopIds.containsAll(target.shopIds);
    }
    public void require(Long shopId) {
        if(!allows(shopId)) throw new BizException(ResultCode.FORBIDDEN,"无权访问此门店");
    }
    public <T> com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<T> restrict(
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<T> query,
            com.baomidou.mybatisplus.core.toolkit.support.SFunction<T,?> column) {
        if(mode==Mode.NONE) query.apply("1=0");
        else if(mode==Mode.SET) query.in(column,shopIds);
        return query;
    }
    public ShopScope narrow(Long shopId) {
        if(shopId==null) return this;
        require(shopId);return new ShopScope(Mode.SET,Set.of(shopId),authorizationVersion);
    }
}

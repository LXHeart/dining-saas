package com.dining.saas.module.member.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dining.saas.module.member.mapper.*;
import com.dining.saas.module.order.entity.StoredAccount;
import com.dining.saas.module.order.mapper.StoredAccountMapper;
import com.dining.saas.security.MemberAssetAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;

@Service @RequiredArgsConstructor
public class AdminMemberAssetService {
    private final MemberAssetAccess access;
    private final PointAccountMapper points;
    private final MemberGrowthMapper growth;
    private final MemberLevelConfigMapper levels;
    private final StoredAccountMapper stored;
    public Map<String,Object> read(Long id) {
        access.asset(id);
        var p=points.findByMember(id);var g=growth.findByMember(id);
        var s=stored.selectOne(new LambdaQueryWrapper<StoredAccount>().eq(StoredAccount::getMemberId,id));
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("memberId",id);out.put("assetScope","TENANT_SHARED");
        out.put("point",p==null?Long.valueOf(0):p.getBalance());out.put("pointTotalEarn",p==null?Long.valueOf(0):p.getTotalEarn());
        out.put("growthTotal",g==null?Integer.valueOf(0):g.getGrowthTotal());out.put("level",g==null?null:g.getLevel());
        String name=null;
        if(g!=null&&g.getLevel()!=null) name=levels.activeList().stream().filter(l->g.getLevel().equals(l.getLevel())).map(l->l.getName()).findFirst().orElse(null);
        out.put("levelName",name);out.put("storedBalance",s==null?Long.valueOf(0):s.getBalance());out.put("giftBalance",s==null?Long.valueOf(0):s.getGiftBalance());
        out.put("frozenPrincipal",s==null?Long.valueOf(0):s.getFrozenPrincipal());out.put("frozenGift",s==null?Long.valueOf(0):s.getFrozenGift());
        out.put("assetStates",Map.of("point",p==null?"ABSENT":state(p.getBalance(),p.getTotalEarn()),
            "growth",g==null?"ABSENT":state(g.getGrowthTotal(),g.getLevel()),"stored",s==null?"ABSENT":state(s.getBalance(),s.getGiftBalance(),s.getFrozenPrincipal(),s.getFrozenGift())));
        return out;
    }
    private String state(Object... fields){return Arrays.stream(fields).anyMatch(Objects::isNull)?"UNAVAILABLE":"PRESENT";}
}

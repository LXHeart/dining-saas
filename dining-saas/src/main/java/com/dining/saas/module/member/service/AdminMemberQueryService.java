package com.dining.saas.module.member.service;

import com.dining.saas.common.*;
import com.dining.saas.module.member.mapper.*;
import com.dining.saas.module.pay.crypto.SecretCipher;
import com.dining.saas.security.MemberAssetAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;

/** IF015: safe tenant member projection; asset queries are a separate authorized SQL branch. */
@Service @RequiredArgsConstructor
public class AdminMemberQueryService {
    private final AdminMemberStatsMapper statsMapper;
    private final MemberLevelConfigMapper levelConfigMapper;
    private final SecretCipher secretCipher;
    private final MemberAssetAccess access;
    private static final List<String> ASSETS=List.of("level","levelName","growthTotal","pointBalance","storedBalance","giftBalance");
    public record MemberListItem(Long id,String nickname,String phoneMasked,String avatarUrl,
        Integer level,String levelName,Long growthTotal,Long pointBalance,Long storedBalance,Long giftBalance,
        int status,Long createdAt,String phoneState,String assetAccess,
        String dataScope,List<String> restrictedFields,Map<String,String> assetStates) {}

    public PageResult<MemberListItem> list(String keyword,Integer level,Integer status,Long pointMin,Long pointMax,
        Long storedMin,Long storedMax,String orderBy,long page,long pageSize) {
        boolean assets=access.list();
        String order=orderBy==null||orderBy.isBlank()?"createdAt":orderBy;
        if(!assets && (level!=null||pointMin!=null||pointMax!=null||storedMin!=null||storedMax!=null||!"createdAt".equals(order)))
            throw new BizException(ResultCode.FORBIDDEN,"资产筛选和排序需要独立的会员资产查看权限");
        if(page<1||pageSize<1||pageSize>100||page>Long.MAX_VALUE/pageSize) throw new BizException(ResultCode.PARAM_ERROR,"分页参数非法");
        if(level!=null&&level<1 || status!=null&&status!=0&&status!=1) throw new BizException(ResultCode.PARAM_ERROR,"会员筛选非法");
        if(pointMin!=null&&pointMax!=null&&pointMin>pointMax || storedMin!=null&&storedMax!=null&&storedMin>storedMax)
            throw new BizException(ResultCode.PARAM_ERROR,"区间下限不能大于上限");
        if(!Set.of("createdAt","pointBalance","storedBalance").contains(order)) throw new BizException(ResultCode.PARAM_ERROR,"排序字段非法");
        String kw=keyword==null||keyword.isBlank()?null:keyword.trim();
        if(kw!=null&&kw.length()>64)throw new BizException(ResultCode.PARAM_ERROR,"昵称检索不能超过64个字符");
        if(kw!=null&&kw.matches("1\\d{10}"))
            throw new BizException(ResultCode.FORBIDDEN,"PHONE_SEARCH_UNAVAILABLE：本页仅支持昵称检索，手机号检索尚未开放");
        long total=statsMapper.countMembers(kw,assets,level,status,pointMin,pointMax,storedMin,storedMax);
        Map<Integer,String> names=new HashMap<>();
        if(assets&&total>0) for(var c:levelConfigMapper.activeList()) names.put(c.getLevel(),c.getName());
        var rows=total==0?List.<MemberListItem>of():statsMapper.listMembers(kw,assets,level,status,pointMin,pointMax,
            storedMin,storedMax,order,(page-1)*pageSize,(int)pageSize).stream().map(r->{
                var phone=phone(r.getPhoneEnc());
                return new MemberListItem(r.getId(),r.getNickname(),phone.masked(),r.getAvatarUrl(),
                    assets?r.getGrowthLevel():null,assets?names.get(r.getGrowthLevel()):null,
                    assets?(r.getGrowthAccountId()==null?Long.valueOf(0):r.getGrowthTotal()):null,assets?r.getPointBalance():null,
                    assets?r.getStoredBalance():null,assets?r.getGiftBalance():null,
                    r.getStatus()==null?0:r.getStatus(),millis(r.getCreatedAt()),phone.state(),assets?"ALLOWED":"RESTRICTED",
                    "TENANT_SHARED_MEMBER_POOL",assets?List.of():ASSETS,Map.of("point",assets?state(r.getPointAccountId(),r.getPointBalance()):"RESTRICTED",
                        "stored",assets?state(r.getStoredAccountId(),r.getStoredBalance(),r.getGiftBalance()):"RESTRICTED",
                        "growth",assets?state(r.getGrowthAccountId(),r.getGrowthTotal(),r.getGrowthLevel()):"RESTRICTED"));
            }).toList();
        return PageResult.of(page,pageSize,total,rows);
    }
    private String state(Long id,Object... fields){return id==null?"ABSENT":Arrays.stream(fields).anyMatch(Objects::isNull)?"UNAVAILABLE":"PRESENT";}
    private Long millis(java.time.LocalDateTime t){return t==null?null:t.atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();}
    private record Phone(String state,String masked){}
    private Phone phone(byte[] packed){
        if(packed==null||packed.length==0)return new Phone("UNBOUND",null);
        try{String raw=secretCipher.decryptToString(packed);if(raw==null||!raw.matches("1\\d{10}"))return new Phone("UNAVAILABLE",null);
            return new Phone("MASKED",mask(raw));}catch(Exception ignored){return new Phone("UNAVAILABLE",null);}
    }
    static String mask(String phone){return phone==null?null:phone.length()==11?phone.substring(0,3)+"****"+phone.substring(7):"****";}
}

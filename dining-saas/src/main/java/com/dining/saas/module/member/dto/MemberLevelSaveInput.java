package com.dining.saas.module.member.dto;

import com.dining.saas.common.BizException;
import com.dining.saas.module.member.entity.MemberLevelConfig;
import com.dining.saas.module.member.service.MemberLevelConfigService.SaveRequest;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** MB07 accepts business configuration only; entity/system fields never enter the write path. */
public final class MemberLevelSaveInput {
    private MemberLevelSaveInput() {}
    public static SaveRequest parse(JsonNode body) {
        fields(body,Set.of("levels"));var list=body.get("levels");
        if(list==null||!list.isArray()||list.isEmpty())throw invalid("levels");
        List<MemberLevelConfig> levels=new ArrayList<>();
        for(var c:list){
            fields(c,Set.of("level","name","growthThreshold","discountPercent","pointRate","iconUrl","description","status"));
            var row=new MemberLevelConfig();row.setLevel(integer(c,"level"));row.setName(text(c,"name"));
            row.setGrowthThreshold(integer(c,"growthThreshold"));row.setDiscountPercent(integer(c,"discountPercent"));row.setPointRate(integer(c,"pointRate"));row.setStatus(integer(c,"status"));
            row.setIconUrl(text(c,"iconUrl"));row.setDescription(text(c,"description"));levels.add(row);
        }
        return new SaveRequest(levels);
    }
    private static void fields(JsonNode body,Set<String> allowed){if(body==null||!body.isObject())throw invalid("等级条目");body.fieldNames().forEachRemaining(k->{if(!allowed.contains(k))throw invalid(k);});}
    private static Integer integer(JsonNode body,String key){var v=body.get(key);if(v==null||!v.isIntegralNumber()||!v.canConvertToInt())throw invalid(key);return v.intValue();}
    private static String text(JsonNode body,String key){var v=body.get(key);if(v==null||v.isNull())return null;if(!v.isTextual())throw invalid(key);return v.textValue();}
    private static BizException invalid(String key){return new BizException(1000,"参数不合法："+key);}
}

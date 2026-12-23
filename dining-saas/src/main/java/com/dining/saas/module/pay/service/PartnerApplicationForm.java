package com.dining.saas.module.pay.service;

import com.dining.saas.common.*;
import com.dining.saas.module.pay.gateway.PartnerWxPayClient;
import com.dining.saas.module.pay.entity.MerchantPayConfig;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import javax.crypto.Cipher;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Supported corporate/individual food-business intake. Provider IDs and settlement policy are server-owned. */
public final class PartnerApplicationForm {
    private PartnerApplicationForm(){}
    public static final Set<String> FIELDS=Set.of("subjectType","contactName","contactPhone","contactEmail","licenseCopy","licenseNumber","merchantName","legalPerson","licenseAddress","licenseBegin","licenseEnd","idCardCopy","idCardNational","idCardName","idCardNumber","idCardAddress","idBegin","idEnd","merchantShortname","servicePhone","bankAccountType","accountBank","bankBranchId","bankAddressCode","bankName","accountName","accountNumber","qualifications","miniProgramPics","beneficiaries","owner");
    public static JsonNode validate(JsonNode form,boolean complete){
        if(form==null||!form.isObject()||form.toString().length()>48000)throw invalid("收款申请资料无效");
        form.fieldNames().forEachRemaining(k->{if(!FIELDS.contains(k))throw invalid("不支持的申请字段："+k);});
        for(var field:form.properties()){
            if("owner".equals(field.getKey())){if(!field.getValue().isBoolean())throw invalid("受益所有人确认无效");continue;}
            if(Set.of("qualifications","miniProgramPics","beneficiaries").contains(field.getKey()))continue;
            if(!field.getValue().isTextual()||field.getValue().textValue().length()>512)throw invalid("申请字段格式无效："+field.getKey());
        }
        for(String field:List.of("qualifications","miniProgramPics"))validateMediaList(form.path(field));
        if(!complete)return form.deepCopy();
        for(String field:List.of("subjectType","contactName","contactPhone","contactEmail","licenseCopy","licenseNumber","merchantName","legalPerson","idCardCopy","idCardNational","idCardName","idCardNumber","idBegin","idEnd","merchantShortname","servicePhone","bankAccountType","accountBank","bankAddressCode","accountName","accountNumber"))text(form,field);
        if(!Set.of("SUBJECT_TYPE_ENTERPRISE","SUBJECT_TYPE_INDIVIDUAL").contains(text(form,"subjectType")))throw invalid("请选择企业或个体工商户");
        if(!Set.of("BANK_ACCOUNT_TYPE_CORPORATE","BANK_ACCOUNT_TYPE_PERSONAL").contains(text(form,"bankAccountType")))throw invalid("结算账户类型无效");
        if("SUBJECT_TYPE_ENTERPRISE".equals(text(form,"subjectType"))){text(form,"idCardAddress");if(!"BANK_ACCOUNT_TYPE_CORPORATE".equals(text(form,"bankAccountType")))throw invalid("企业需使用对公结算账户");}
        if(!text(form,"contactPhone").matches("1[0-9]{10}")||!text(form,"idCardNumber").matches("[0-9]{17}[0-9Xx]")||!text(form,"accountNumber").matches("[0-9]{8,32}"))throw invalid("请核对联系电话、身份证号和银行账号");
        if(form.path("qualifications").isMissingNode()||form.path("qualifications").isEmpty())throw invalid("请上传餐饮经营资质");
        if(!text(form,"contactName").equals(text(form,"legalPerson"))||!text(form,"idCardName").equals(text(form,"legalPerson")))throw invalid("本入口需由法定代表人担任管理员并提供本人证件");
        var ubos=form.path("beneficiaries");
        if("SUBJECT_TYPE_ENTERPRISE".equals(text(form,"subjectType"))&&!form.path("owner").asBoolean(false)&&(!ubos.isArray()||ubos.isEmpty()))throw invalid("请填写受益所有人或确认法人为唯一受益所有人");if(!ubos.isMissingNode()&&(!ubos.isArray()||ubos.size()>4))throw invalid("受益人资料最多4人");
        if(ubos.isArray())for(var b:ubos){if(!b.isObject())throw invalid("受益人资料无效");b.fieldNames().forEachRemaining(k->{if(!Set.of("name","number","address","begin","end","copy","national").contains(k))throw invalid("受益人资料字段无效");});for(String f:List.of("name","number","address","begin","end","copy","national"))text(b,f);}
        return form.deepCopy();
    }
    public static Set<String> media(JsonNode form){
        Set<String> ids=new HashSet<>();for(String key:List.of("licenseCopy","idCardCopy","idCardNational"))ids.add(text(form,key));
        for(String key:List.of("qualifications","miniProgramPics"))for(var id:form.path(key))ids.add(id.asText());
        for(var b:form.path("beneficiaries")){ids.add(text(b,"copy"));ids.add(text(b,"national"));}return ids;
    }
    public static void validateMediaList(JsonNode list){
        if(list.isMissingNode())return;
        if(!list.isArray()||list.size()>5)throw invalid("每类材料最多5张图片");
        var seen=new HashSet<String>();
        for(var id:list)if(!id.isTextual()||id.asText().isBlank()||id.asText().length()>256||!seen.add(id.asText()))throw invalid("材料标识无效或重复");
    }
    public static void requireMiniProgramPics(JsonNode form,boolean required){
        validateMediaList(form.path("miniProgramPics"));
        if(required&&(form.path("miniProgramPics").isMissingNode()||form.path("miniProgramPics").isEmpty()))
            throw invalid("微信审核所需的店铺页面截图尚未准备，请联系平台处理；你也可以补充本店截图");
    }
    public static ObjectNode build(ObjectMapper json,JsonNode f,String businessCode,ServiceProviderSettings settings,MerchantPayConfig credentials){
        validate(f,true);if(settings.getSettlementId().isBlank()||settings.getQualificationType().isBlank())throw new BizException(3013,"平台需先配置适用的餐饮结算规则");
        var root=json.createObjectNode().put("business_code",businessCode);
        root.putObject("contact_info").put("contact_type","LEGAL").put("contact_name",encrypt(credentials,text(f,"contactName"))).put("mobile_phone",encrypt(credentials,text(f,"contactPhone"))).put("contact_email",encrypt(credentials,text(f,"contactEmail")));
        var subject=root.putObject("subject_info").put("subject_type",text(f,"subjectType"));
        var license=subject.putObject("business_license_info").put("license_copy",text(f,"licenseCopy")).put("license_number",text(f,"licenseNumber")).put("merchant_name",text(f,"merchantName")).put("legal_person",text(f,"legalPerson"));
        optional(license,"license_address",f,"licenseAddress");optional(license,"period_begin",f,"licenseBegin");optional(license,"period_end",f,"licenseEnd");
        var identity=subject.putObject("identity_info").put("id_doc_type","IDENTIFICATION_TYPE_IDCARD").put("owner",f.path("owner").asBoolean(true));
        var card=identity.putObject("id_card_info");
        card.put("id_card_copy",text(f,"idCardCopy")).put("id_card_national",text(f,"idCardNational")).put("id_card_name",encrypt(credentials,text(f,"idCardName"))).put("id_card_number",encrypt(credentials,text(f,"idCardNumber"))).put("card_period_begin",text(f,"idBegin")).put("card_period_end",text(f,"idEnd"));
        if(!f.path("idCardAddress").asText().isBlank())card.put("id_card_address",encrypt(credentials,text(f,"idCardAddress")));
        if(f.path("beneficiaries").isArray()&&!f.path("beneficiaries").isEmpty()){
            var array=subject.putArray("ubo_info_list");for(var b:f.path("beneficiaries"))array.addObject().put("ubo_id_doc_type","IDENTIFICATION_TYPE_IDCARD").put("ubo_id_doc_copy",text(b,"copy")).put("ubo_id_doc_copy_back",text(b,"national")).put("ubo_id_doc_name",encrypt(credentials,text(b,"name"))).put("ubo_id_doc_number",encrypt(credentials,text(b,"number"))).put("ubo_id_doc_address",encrypt(credentials,text(b,"address"))).put("ubo_period_begin",text(b,"begin")).put("ubo_period_end",text(b,"end"));
        }
        var business=root.putObject("business_info").put("merchant_shortname",text(f,"merchantShortname")).put("service_phone",text(f,"servicePhone"));
        var sales=business.putObject("sales_info");sales.putArray("sales_scenes_type").add("SALES_SCENES_MINI_PROGRAM");
        var mini=sales.putObject("mini_program_info").put("mini_program_appid",credentials.getAppid());
        if(f.path("miniProgramPics").isArray()&&!f.path("miniProgramPics").isEmpty())mini.set("mini_program_pics",f.path("miniProgramPics").deepCopy());
        root.putObject("settlement_info").put("settlement_id",settings.getSettlementId()).put("qualification_type",settings.getQualificationType()).set("qualifications",f.path("qualifications").deepCopy());
        var bank=root.putObject("bank_account_info").put("bank_account_type",text(f,"bankAccountType")).put("account_bank",text(f,"accountBank")).put("bank_address_code",text(f,"bankAddressCode")).put("account_name",encrypt(credentials,text(f,"accountName"))).put("account_number",encrypt(credentials,text(f,"accountNumber")));
        optional(bank,"bank_branch_id",f,"bankBranchId");optional(bank,"bank_name",f,"bankName");return root;
    }
    private static String encrypt(MerchantPayConfig c,String value){
        try{Cipher cipher=Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding");cipher.init(Cipher.ENCRYPT_MODE,PartnerWxPayClient.publicKey(c.getWechatPublicKey()));return Base64.getEncoder().encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new BizException(3013,"申请资料加密失败，请联系平台");}
    }
    private static void optional(ObjectNode out,String target,JsonNode form,String source){String value=form.path(source).asText("");if(!value.isBlank())out.put(target,value);}
    private static String text(JsonNode node,String key){var v=node.path(key);if(!v.isTextual()||v.asText().isBlank()||v.asText().length()>512)throw invalid("请填写完整资料："+key);return v.asText().trim();}
    private static BizException invalid(String message){return new BizException(ResultCode.PARAM_ERROR,message);}
}

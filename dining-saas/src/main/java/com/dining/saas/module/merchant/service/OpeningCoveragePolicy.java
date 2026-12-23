package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.merchant.dto.ShopResourceInput;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;

/** Fixed build inputs; persisted control rows cannot choose their validator. */
final class OpeningCoveragePolicy {
    static final String SCHEMA_VERSION="opening-coverage-schema-v1";
    static final String READER_VERSION="opening-coverage-reader-v1";
    static final String POLICY_VERSION="opening-eight-local-v1";
    static final String CONTROL_VERSION="opening-coverage-control-v1";
    static final String SCHEMA_HASH="1f734e9217ab6f9a274cb8f52868ccd3d3f53e8935e29dc2a0b95922792bd526";
    static final String POLICY_HASH="b23297a6d45f4b202deb3e4a734027d9fa216a078e028f021cdb4aa5d6f95512";
    static final boolean ACTIVATION_SUPPORTED=false;
    private OpeningCoveragePolicy() {}
    static JsonNode schema(){return resource("/opening-coverage-schema.json",SCHEMA_HASH);}
    static void verify(){schema();resource("/opening-coverage-policy-v1.json",POLICY_HASH);}
    private static JsonNode resource(String name,String hash){
        try(var stream=OpeningCoveragePolicy.class.getResourceAsStream(name)) {
            if(stream==null)throw error("COV_SCHEMA_INCOMPATIBLE");
            String raw=new String(stream.readAllBytes(),StandardCharsets.UTF_8);
            if(!ShopResourceInput.sha(raw).equals(hash))throw error("COV_SCHEMA_INCOMPATIBLE");
            return ShopResourceInput.strict(raw);
        }catch(Exception e){throw error("COV_SCHEMA_INCOMPATIBLE");}
    }
    static void activate(){throw error("COV_ACTIVATION_NOT_IMPLEMENTED");}
    static BizException error(String reason){return new BizException(3013,reason);}
}

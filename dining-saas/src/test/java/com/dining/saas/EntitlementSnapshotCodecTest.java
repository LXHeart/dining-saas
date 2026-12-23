package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.module.entitlement.service.EntitlementSnapshotCodec;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EntitlementSnapshotCodecTest {
    final EntitlementSnapshotCodec codec=new EntitlementSnapshotCodec();

    @Test void canonicalKeyOrderRetainsNullAndArrayOrder() {
        var a=codec.encode("{\"z\":[3,2],\"a\":{\"price\":null,\"limit\":0}}");
        var b=codec.encode("{\"a\":{\"limit\":0,\"price\":null},\"z\":[3,2]}");
        assertEquals(a,b);
        assertNotEquals(a.hash(),codec.encode("{\"a\":{\"limit\":0,\"price\":0},\"z\":[3,2]}").hash());
        assertNotEquals(a.hash(),codec.encode("{\"a\":{\"limit\":0,\"price\":null},\"z\":[2,3]}").hash());
    }
    @Test void ambiguousDuplicateFieldsAndTrailingDocumentsAreRejected() {
        for(String input:new String[]{"{\"price\":null,\"price\":0}","{\"a\":1} {}","[]","null","{"})
            assertEquals(3013,assertThrows(BizException.class,()->codec.encode(input)).getCode());
    }
    @Test void verifiesOriginalBytesRatherThanAcceptingCanonicalizedTampering() throws Exception {
        String original="{ \"z\": 2, \"a\": null }";
        String hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(original.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertEquals(2,codec.verified(original,hash).get("z").asInt());
        assertEquals(3019,assertThrows(BizException.class,()->codec.verified(codec.encode(original).json(),hash)).getCode());
    }
    @Test void tamperingCannotBeSilentlyReadAndReturnedTreeIsDetached() {
        var original=codec.encode("{\"serviceEnd\":10,\"price\":null}");
        assertEquals(3019,assertThrows(BizException.class,()->codec.verified("{\"serviceEnd\":11,\"price\":null}",original.hash())).getCode());
        ((ObjectNode)codec.verified(original.json(),original.hash())).put("serviceEnd",999);
        assertEquals(10,codec.verified(original.json(),original.hash()).get("serviceEnd").asInt());
    }
}

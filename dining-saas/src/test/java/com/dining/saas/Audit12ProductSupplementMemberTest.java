package com.dining.saas;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class Audit12ProductSupplementMemberTest extends Audit12ProductSupplementSupport {
 @Test void storedPagesGrowthAndDateStart()throws Exception{
  try(var app=app(true)){var a=seed();String token=mini(app,a);var j=db();
   var ids=new HashMap<String,Set<Long>>();
   for(int i=0;i<25;i++)for(int account:List.of(1,2)){long f=id();String kind=account==1?"PRINCIPAL":"GIFT";ids.computeIfAbsent(kind,k->new HashSet<>()).add(f);j.update("INSERT INTO stored_flow(id,merchant_id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key,created_at) VALUES(?,?,?,?,1,?,7,11,18,?,'2026-12-01 00:00:00.000')",f,a.tenant(),a.member(),"PS12-unlinked-"+f,account,"PS12F"+f);}
   for(String kind:List.of("PRINCIPAL","GIFT")){
    String path="/mini/member/asset-flows?kind="+kind+"&dateStart=2026-12-01&dateEnd=2026-12-01";
    var first=ok(http("GET",path,token,null,null));assertEquals(25,first.path("total").asInt());assertEquals(20,first.path("records").size());
    long newer=id();j.update("INSERT INTO stored_flow(id,merchant_id,member_id,biz_no,biz_type,account_type,amount,before_balance,after_balance,idempotent_key,created_at) VALUES(?,?,?,?,1,?,9,18,27,?,'2026-12-01 00:00:00.000')",newer,a.tenant(),a.member(),"PS12-unlinked-"+newer,kind.equals("PRINCIPAL")?1:2,"PS12F"+newer);
    String next=path+"&page=2&snapshotMaxId="+first.path("snapshotMaxId").asText()+"&cursorBeforeId="+first.path("nextCursor").asText();
    var second=ok(http("GET",next,token,null,null));var retry=ok(http("GET",next,token,null,null));assertEquals(second,retry);assertEquals(5,second.path("records").size());assertEquals(25,second.path("total").asInt());assertFalse(second.path("hasMore").asBoolean());
    Set<Long> found=new HashSet<>();for(var p:List.of(first,second))for(var row:p.path("records")){assertTrue(found.add(row.path("flowId").asLong()));assertEquals(kind,row.path("kind").asText());assertEquals("FEN",row.path("unit").asText());assertEquals(7,row.path("amount").asLong());assertEquals(11,row.path("beforeBalance").asLong());assertEquals(18,row.path("afterBalance").asLong());assertTrue(row.path("source").path("detail").isNull());}assertEquals(ids.get(kind),found);
    var refreshed=ok(http("GET",path,token,null,null));assertEquals(26,refreshed.path("total").asInt());assertEquals(newer,refreshed.path("records").get(0).path("flowId").asLong());
    event("TC-AD023-STORED-PAGE",Map.of("tenant",a.tenant(),"kind",kind,"oldSnapshot",first.path("snapshotMaxId"),"readIds",found,"newId",newer,"newSnapshot",refreshed.path("snapshotMaxId"),"counts",List.of(20,5),"dateStartIncluded",true));
   }
   long g=id();j.update("INSERT INTO growth_flow(id,merchant_id,member_id,biz_no,biz_type,growth,before_value,after_value,idempotent_key,created_at) VALUES(?,?,?,?,1,7,11,18,?,'2026-12-01 00:00:00.000')",g,a.tenant(),a.member(),"PS12G"+g,"PS12G"+g);
   var growth=ok(http("GET","/mini/member/asset-flows?kind=GROWTH&dateStart=2026-12-01&dateEnd=2026-12-01",token,null,null));assertEquals(1,growth.path("total").asInt());var row=growth.path("records").get(0);assertEquals(g,row.path("flowId").asLong());assertEquals("GROWTH",row.path("unit").asText());assertEquals(7,row.path("amount").asLong());assertEquals(11,row.path("beforeBalance").asLong());assertEquals(18,row.path("afterBalance").asLong());retained(a);
  }finally{event("CLOSED",Map.of("port",port,"prefix","PS12"));}
 }
}

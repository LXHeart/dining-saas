package com.dining.saas;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Reuses the owned configuration identity; never replays historical area creation. */
class BizQaArchUiRuntimeTest extends BizQaSupport {
 @Test void serveOriginalConfigurationIdentity()throws Exception {
  long tenant=9260960633001L,shop=9260960633002L,user=9260960633033L;Path dir=Path.of(Objects.requireNonNull(System.getenv("BIZ_UI_PRIVATE_RUNTIME")));Files.createDirectories(dir);Files.setPosixFilePermissions(dir,PosixFilePermissions.fromString("rwx------"));assertFalse(Files.exists(dir.resolve("finish")));
  try(var app=start(Map.of())){
   assertEquals(List.of("account:manage"),fresh().queryForList("SELECT p.perm_code FROM admin_permission p JOIN admin_role_permission rp ON rp.perm_id=p.id JOIN admin_user_role ur ON ur.role_id=rp.role_id WHERE ur.user_id=?",String.class,user));
   var old=fresh().queryForMap("SELECT CAST(id AS CHAR) id,name,merchant_id,shop_id FROM table_area WHERE id=122324323148984320");assertEquals("浏览器区域",old.get("name"));
   Path cred=dir.resolve("credentials.json");Files.createFile(cred,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));JSON.writeValue(cred.toFile(),Map.of("config",BizQaUiRuntimeTest.browserLogin(new Staff(tenant,user,shop,0,""))));
   save("ui-ready",Map.of("baseUrl","http://127.0.0.1:"+port,"pid",ProcessHandle.current().pid(),"tenant",tenant,"shop",shop,"user",user,"privateCredentials",cred.toString(),"originalArea",old,"expiresAt",Instant.now().plusSeconds(1800).toString()));event("ARCH_UI_READY",Map.of("tenant",tenant,"shop",shop,"user",user,"fixtureMaintenance","owned ephemeral credential rotation only; permissions and original area unchanged"));
   Instant end=Instant.now().plusSeconds(1800);int snap=0;while(!Files.exists(dir.resolve("finish"))&&Instant.now().isBefore(end)){if(Files.exists(dir.resolve("snapshot"))){BizQaUiRuntimeTest.snapshot(tenant,"ui-sql-"+(++snap));Files.delete(dir.resolve("snapshot"));}Thread.sleep(200);}
   BizQaUiRuntimeTest.snapshot(tenant,"ui-sql-end");assertEquals(old,fresh().queryForMap("SELECT CAST(id AS CHAR) id,name,merchant_id,shop_id FROM table_area WHERE id=122324323148984320"));assertTrue(Files.exists(dir.resolve("finish")),"UI lease expired");
  }finally{Files.deleteIfExists(dir.resolve("credentials.json"));event("ARCH_UI_STOP",Map.of("httpPort",port,"credentialsDeleted",true));}
 }
}

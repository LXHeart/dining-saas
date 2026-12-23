package com.dining.saas;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** Explicitly configured owned QA server. No fallback to a primary/production socket. */
final class OwnedQaDatabase {
    static int port() {return Integer.getInteger("dining.test.owned-port",3417);}
    static String root() {
        String root=System.getProperty("dining.test.owned-root","/tmp/y2-DEV-prepaid-20261105-01");
        assertTrue(root.matches("/tmp/y2-DEV-[A-Za-z0-9-]+"),"Owned cycle root required");return root;
    }
    static String dataDir() {return root()+"/mysql-data/";}
    static void verify(JdbcTemplate jdbc) {
        assertNotEquals(3306,port());assertNotEquals(33060,port());
        assertEquals(port(),jdbc.queryForObject("SELECT @@port",Integer.class));
        assertEquals(dataDir(),jdbc.queryForObject("SELECT @@datadir",String.class));
        assertEquals("dining_saas",jdbc.queryForObject("SELECT DATABASE()",String.class));
        assertEquals(port()+"\t"+dataDir(),run("SELECT @@port,@@datadir",false));
    }
    static String sql(JdbcTemplate jdbc,String sql) {verify(jdbc);return run(sql,false);}
    static void trigger(JdbcTemplate jdbc,Long merchantId,String ddl) {
        verify(jdbc);assertTrue(ddl.contains("merchant_id="+merchantId));run(ddl,true);
    }
    private static String run(String sql,boolean delimiter) {
        try {
            var command=new ArrayList<>(List.of("/opt/homebrew/bin/mysql","--no-defaults","--socket="+root()+"/mysql.sock","-uroot","--batch","--skip-column-names","dining_saas"));
            if(delimiter)command.add("--delimiter=//");
            command.add("-e");command.add(delimiter?sql+"//":sql);
            Process p=new ProcessBuilder(command).redirectErrorStream(true).start();
            assertTrue(p.waitFor(10,TimeUnit.SECONDS));String out=new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0,p.exitValue(),out);return out.strip();
        }catch(Exception e){throw new AssertionError("Owned QA SQL failed",e);}
    }
}

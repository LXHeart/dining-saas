package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** SYNTHETIC_TEST_ONLY: actual temporary exec/flock, no database creation or application launch. */
class OpeningProfileCoordinatorTest {
    @Test void actualCoordinatorSqlMatchesTheVerifierByteForByte()throws Exception{
        String script="import importlib.util,json;from pathlib import Path;"
                +"p=Path('scripts/opening-profile-coordinator.py');s=importlib.util.spec_from_file_location('c',p);"
                +"c=importlib.util.module_from_spec(s);s.loader.exec_module(c);"
                +"print(json.dumps({'account':c.ACCOUNT_TEMPLATE,'seed':c.SEED_SQL}))";
        var process=new ProcessBuilder("python3","-I","-B","-c",script).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10,TimeUnit.SECONDS));
        String output=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
        assertEquals(0,process.exitValue(),output);
        var actual=OpeningCoverageCodec.JSON.readTree(output);
        assertEquals(OpeningProfileCustodyEvidence.ACCOUNT_TEMPLATE,actual.get("account").asText());
        assertEquals(OpeningProfileCustodyEvidence.SEED_SQL,actual.get("seed").asText());
    }
    @Test void fixedCoordinatorPreservesCustodyAndPrivateInput()throws Exception{
        var process=new ProcessBuilder("python3","-I","-B",Path.of("src/test/python/test_opening_profile_coordinator.py").toAbsolutePath().toString()).redirectErrorStream(true).start();
        if(!process.waitFor(30,TimeUnit.SECONDS)){process.destroyForcibly();fail("bounded coordinator test timeout");}
        String output=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
        assertEquals(0,process.exitValue(),output);assertTrue(output.contains("Ran 11 tests"),output);
    }
}

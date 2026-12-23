package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** SYNTHETIC_TEST_ONLY: Python filesystem and real pipe checks, not a frozen application launch. */
class OpeningLocalLauncherTransportTest {
    @Test void adversarialLauncherTransportSuite() throws Exception {
        var process=new ProcessBuilder("python3","-I","-B",Path.of("src/test/python/test_opening_local_launcher.py").toAbsolutePath().toString())
                .redirectErrorStream(true).start();
        assertTrue(process.waitFor(30,TimeUnit.SECONDS),"bounded Python transport tests");
        String output=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
        assertEquals(0,process.exitValue(),output);assertTrue(output.contains("Ran 33 tests"),output);
    }
}

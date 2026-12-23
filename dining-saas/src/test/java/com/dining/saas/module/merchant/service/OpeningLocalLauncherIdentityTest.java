package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.rejected;

class OpeningLocalLauncherIdentityTest {
    static final String ID="11111111-1111-1111-1111-111111111111";
    List<String> args(){return new ArrayList<>(List.of("-I","-B",OpeningLocalLauncherIdentity.ROOT.resolve(OpeningLocalLauncherIdentity.SCRIPT).toString(),"--launch-id",ID));}
    @Test void fixedSourceBytesMatchCompiledAnchor(){
        assertEquals(OpeningLocalLauncherIdentity.ISSUER_HASH,OpeningLocalBootstrapFiles.digest(Path.of("scripts/opening-local-launcher.py")));
        assertEquals(OpeningLocalLauncherIdentity.PROBE_HASH,OpeningLocalBootstrapFiles.digest(Path.of("src/main/java/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java")));
    }
    @Test void exactInterpreterAndInvocationAreAcceptedOnlyAsData(){assertDoesNotThrow(()->OpeningLocalLauncherIdentity.invocation(OpeningLocalLauncherIdentity.INTERPRETER,args(),ID));}
    @ParameterizedTest @ValueSource(strings={"shell","other-python","command","module","relative-script","copy","environment-root","missing-isolation","extra-option","different-launch"})
    void callerCannotRedirectTrustAnchor(String kind){
        var executable=OpeningLocalLauncherIdentity.INTERPRETER;var arguments=args();
        switch(kind){
            case "shell"->executable=Path.of("/bin/zsh");case "other-python"->executable=Path.of("/usr/bin/python3");
            case "command"->arguments.set(2,"-c");case "module"->arguments.set(2,"-m");
            case "relative-script"->arguments.set(2,"bin/opening-local-launcher.py");case "copy"->arguments.set(2,"/tmp/opening-local-launcher.py");
            case "environment-root"->arguments.add("--root=/tmp/other");case "missing-isolation"->arguments.remove("-I");
            case "extra-option"->arguments.add("--test");case "different-launch"->arguments.set(4,"22222222-2222-2222-2222-222222222222");
        }
        var actual=executable;rejected(()->OpeningLocalLauncherIdentity.invocation(actual,arguments,ID));
    }
    @Test void directJUnitInvocationCannotProduceVerifiedParent(){
        var input=new OpeningLocalLaunchInput(1,OpeningLocalBootstrapProtocol.CYCLE,ID,OpeningLocalLauncherIdentity.ROOT.toString(),
                "packages/"+"a".repeat(64)+".jar",ID,null,"b".repeat(64),null,"c".repeat(64),"d".repeat(64));
        rejected(()->OpeningLocalLauncherIdentity.current(input));
    }
}

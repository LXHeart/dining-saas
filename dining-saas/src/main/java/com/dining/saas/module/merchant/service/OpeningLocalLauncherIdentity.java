package com.dining.saas.module.merchant.service;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;

/** Fixed local trust anchor. Permit/input files cannot choose their own issuer or parent executable. */
final class OpeningLocalLauncherIdentity {
    static final Path ROOT=Path.of("/Users/LXH/.codex/y2-local-control");
    static final String SCRIPT="bin/opening-local-launcher.py";
    static final String ISSUER_HASH="ed0246bb6056f442a10e85130b8f5db8213b8d120ca12839de45cc9074891a71";
    static final Path INTERPRETER=Path.of("/opt/homebrew/Cellar/python@3.14/3.14.7/Frameworks/Python.framework/Versions/3.14/Resources/Python.app/Contents/MacOS/Python");
    static final String PROBE="bin/com/dining/saas/module/merchant/service/OpeningLocalProcessIdentity.java";
    static final String PROBE_HASH="6ed8bf289ee5780792e61331633137bb30d5b4b5b8befb49c8bdef61e0681fef";

    static final class Current {
        final String pid,uid,launchId;
        final long startedAt;
        final OpeningLocalBootstrapFiles.FrozenFile script,probe;
        private final ProcessHandle parent;
        final OpeningLocalBootstrapFiles.FrozenFiles files;
        private Current(ProcessHandle parent,String uid,String launchId,OpeningLocalBootstrapFiles.FrozenFile script,OpeningLocalBootstrapFiles.FrozenFile probe){
            this.parent=parent;pid=Long.toString(parent.pid());this.uid=uid;this.launchId=launchId;
            startedAt=parent.info().startInstant().orElseThrow(OpeningLocalBootstrapProtocol::untrusted).toEpochMilli();
            this.script=script;this.probe=probe;
            this.files=OpeningLocalBootstrapFiles.freezeFiles(List.of(script,probe),uid);
        }
        /** External bootstrap/watchdog use only; never called by the source tail. */
        boolean unchanged(){
            return unchanged(System.nanoTime(),OpeningLocalBootstrapFiles.STARTUP_BUDGET_NANOS);
        }
        boolean unchanged(long started,long limit){
            try {
                OpeningLocalBootstrapFiles.withinBudget(started,limit);
                check(parent.isAlive()&&ProcessHandle.current().parent().orElseThrow().pid()==parent.pid());
                var info=parent.info();check(info.startInstant().orElseThrow().toEpochMilli()==startedAt);
                invocation(Path.of(info.command().orElseThrow()).toRealPath(),Arrays.asList(info.arguments().orElseThrow()),launchId);
                return files.unchanged(started,limit);
            }catch(Exception failure){return false;}
        }
    }

    static Current current(OpeningLocalLaunchInput input){
        OpeningLocalLaunchInput.validate(input);check(ROOT.toString().equals(input.controlRoot()));return current(input.launchId());
    }
    static Current current(String launchId){
        try {
            OpeningCoverageCodec.uuid(launchId);
            var parent=ProcessHandle.current().parent().orElseThrow(OpeningLocalBootstrapProtocol::untrusted);
            var info=parent.info();
            invocation(Path.of(info.command().orElseThrow()).toRealPath(),Arrays.asList(info.arguments().orElseThrow()),launchId);
            String uid=Long.toString(new com.sun.security.auth.module.UnixSystem().getUid());
            var script=OpeningLocalBootstrapFiles.readExpected(ROOT,SCRIPT,ISSUER_HASH,uid);
            var probe=OpeningLocalBootstrapFiles.readExpected(ROOT,PROBE,PROBE_HASH,uid);
            var current=new Current(parent,uid,launchId,script.file(),probe.file());
            check(current.unchanged());return current;
        }catch(Exception failure){throw untrusted();}
    }

    static void invocation(Path executable,List<String> arguments,String launchId){
        OpeningCoverageCodec.uuid(launchId);
        check(INTERPRETER.equals(executable));
        check(arguments.equals(List.of("-I","-B",ROOT.resolve(SCRIPT).toString(),"--launch-id",launchId)));
    }
    private OpeningLocalLauncherIdentity(){}
}

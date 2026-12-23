package com.dining.saas.module.merchant.service;

import com.dining.saas.DiningSaasApplication;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.springframework.boot.system.ApplicationHome;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;

/** Verifies the actual loaded application, rather than a caller-named package with a matching label. */
final class OpeningLocalRuntimeArtifact {
    private static final Set<String> APPLICATION_OPTIONS=Set.of("server.port","server.address","dining.job.enabled","dining.pay.gateway","spring.datasource.url","spring.datasource.username",
            "dining.wx.component-gateway","dining.wx.component-app-id","dining.wx.component-token","dining.wx.component-aes-key",
            "spring.datasource.hikari.maximum-pool-size","spring.datasource.hikari.minimum-idle","dining.snowflake.worker-id",
            "dining.opening.coverage-schema-enabled","dining.opening.profile-enabled","dining.opening.check-material-enabled",
            "dining.opening.writer-w1a-enabled","dining.opening.writer-w1b-enabled","dining.opening.writer-w1c-enabled",
            "dining.opening.writer-w2-enabled","dining.opening.writer-w3-enabled","dining.opening.rehearsal-schema-enabled","dining.opening.rehearsal-write-enabled");
    private static final Set<String> FORBIDDEN_ENV=Set.of("JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS","_JAVA_OPTIONS","CLASSPATH","LOADER_PATH",
            "SPRING_APPLICATION_JSON","SPRING_CONFIG_LOCATION","SPRING_CONFIG_ADDITIONAL_LOCATION","SPRING_PROFILES_ACTIVE");
    static final class Current {
        final OpeningLocalBootstrapFiles.JarBinding artifact;
        final String pid,parentPid,uid;
        final long startedAt,parentStartedAt;
        private Current(OpeningLocalBootstrapFiles.JarBinding artifact,ProcessHandle self,ProcessHandle parent,String uid){
            this.artifact=artifact;pid=Long.toString(self.pid());parentPid=Long.toString(parent.pid());this.uid=uid;
            startedAt=self.info().startInstant().orElseThrow(OpeningLocalBootstrapProtocol::untrusted).toEpochMilli();
            parentStartedAt=parent.info().startInstant().orElseThrow(OpeningLocalBootstrapProtocol::untrusted).toEpochMilli();
        }
    }
    static Current current(Path trustedRoot,String relative,String uid,String expectedHash){
        try {
            Path expected=OpeningLocalBootstrapFiles.resolve(trustedRoot,relative,uid);
            for(Class<?> anchor:List.of(DiningSaasApplication.class,OpeningLocalRuntimeArtifact.class,OpeningLocalBootstrapProtocol.class)){
                var source=new ApplicationHome(anchor).getSource();
                check(source!=null&&source.isFile()&&source.toPath().toRealPath().equals(expected));
                check(anchor.getClassLoader()==DiningSaasApplication.class.getClassLoader());
            }
            var self=ProcessHandle.current();var parent=self.parent().orElseThrow(OpeningLocalBootstrapProtocol::untrusted);
            Path java=Path.of(System.getProperty("java.home"),"bin","java").toRealPath();
            check(Path.of(self.info().command().orElseThrow(OpeningLocalBootstrapProtocol::untrusted)).toRealPath().equals(java));
            invocation(Arrays.asList(self.info().arguments().orElseThrow(OpeningLocalBootstrapProtocol::untrusted)),System.getenv(),expected);
            // Also inspect the JVM's effective arguments, including options expanded before main().
            for(String argument:ManagementFactory.getRuntimeMXBean().getInputArguments())jvmArgument(argument);
            check(Long.toString(new com.sun.security.auth.module.UnixSystem().getUid()).equals(uid));
            check(String.valueOf(Files.getAttribute(expected,"unix:uid",LinkOption.NOFOLLOW_LINKS)).equals(uid));
            var binding=OpeningLocalBootstrapFiles.jar(trustedRoot,relative,uid,expectedHash);
            try(var input=OpeningLocalRuntimeArtifact.class.getResourceAsStream("/opening-runtime-capabilities.json")){
                check(input!=null);byte[] raw=input.readNBytes(MAX_BYTES+1);check(raw.length<=MAX_BYTES);
                var loaded=parse(new String(raw,StandardCharsets.UTF_8),RuntimeCapabilityCore.class);check(loaded.equals(binding.core()));
            }
            check(OpeningLocalBootstrapFiles.unchanged(binding.file(),uid));return new Current(binding,self,parent,uid);
        }catch(Exception e){throw protocol();}
    }
    static void invocation(List<String> arguments,Map<String,String> environment,Path jar){
        for(String key:FORBIDDEN_ENV)check(environment.get(key)==null||environment.get(key).isBlank());
        int at=arguments.indexOf("-jar");check(at>=1&&at+1<arguments.size()&&at==arguments.lastIndexOf("-jar"));
        check(arguments.get(at+1).equals(jar.toString()));
        var seen=new HashSet<String>();boolean attachDisabled=false;
        for(int i=0;i<at;i++){
            String arg=arguments.get(i);jvmArgument(arg);String key=arg.contains("=")?arg.substring(0,arg.indexOf('=')):arg;
            check(seen.add(key));attachDisabled|=arg.equals("-XX:+DisableAttachMechanism");
        }
        check(attachDisabled);seen.clear();
        for(int i=at+2;i<arguments.size();i++){
            String arg=arguments.get(i);int equals=arg.indexOf('=');check(arg.startsWith("--")&&equals>2&&equals<arg.length()-1&&arg.indexOf(0)<0&&arg.indexOf('\n')<0&&arg.indexOf('\r')<0);
            String key=arg.substring(2,equals);check(APPLICATION_OPTIONS.contains(key)&&seen.add(key));
        }
    }
    private static void jvmArgument(String arg){
        if(arg.equals("-XX:+DisableAttachMechanism")||arg.equals("-Duser.timezone=Asia/Shanghai")||arg.matches("-Xm[sx][1-9][0-9]*[kKmMgG]"))return;
        if(arg.startsWith("-Dopening.local.launch=")){OpeningCoverageCodec.uuid(arg.substring("-Dopening.local.launch=".length()));return;}
        if(arg.startsWith("-Dopening.local.input-sha256=")){OpeningCoverageCodec.sha(arg.substring("-Dopening.local.input-sha256=".length()));return;}
        throw protocol();
    }
    private OpeningLocalRuntimeArtifact(){}
}

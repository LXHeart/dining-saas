package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.jdbc.datasource.AbstractDataSource;
import java.sql.Connection;
import java.util.concurrent.atomic.AtomicInteger;

/** Actual default-DENY and failed foreign launch; positive runtime must be tested using the fixed executable JAR. */
class OpeningLocalProfileLoaderTest {
    @TempDir Path temporary;
    private static final class RejectConnections extends AbstractDataSource {
        final AtomicInteger attempts=new AtomicInteger();
        @Override public Connection getConnection(){attempts.incrementAndGet();throw new AssertionError("Unexpected database access before a verified launch");}
        @Override public Connection getConnection(String username,String password){return getConnection();}
    }
    @Test void normalApplicationWithoutLaunchInputCannotReadOrWriteProfile(){
        assertNull(System.getProperty("opening.local.launch"));assertNull(System.getProperty("opening.local.input-sha256"));
        var source=new RejectConnections();var jdbc=new JdbcTemplate(source);var gate=new OpeningCoverageEntryGate();var loader=new OpeningLocalProfileLoader(jdbc,new MockEnvironment(),gate);
        loader.afterSingletonsInstantiated();assertThrows(BizException.class,()->gate.requireDeployment("OpeningProfileService.save"));
        assertThrows(BizException.class,()->gate.requireHistoryRead("OpeningProfileService.request#PROFILE_SAVE"));assertEquals(0,source.attempts.get());loader.close();
    }
    @Test void selfDeclaredLaunchPropertiesCannotReachInputPipeOrDatabase(){
        String launch=System.getProperty("opening.local.launch"),hash=System.getProperty("opening.local.input-sha256");
        var source=new RejectConnections();var jdbc=new JdbcTemplate(source);var gate=new OpeningCoverageEntryGate();var loader=new OpeningLocalProfileLoader(jdbc,new MockEnvironment(),gate);
        try{
            System.setProperty("opening.local.launch","12345678-1234-1234-1234-123456789abc");System.setProperty("opening.local.input-sha256","a".repeat(64));
            assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),()->assertThrows(BizException.class,loader::afterSingletonsInstantiated));
            assertThrows(BizException.class,()->gate.requireNewIntent("OpeningProfileService.save"));assertEquals(0,source.attempts.get());
        }finally{if(launch==null)System.clearProperty("opening.local.launch");else System.setProperty("opening.local.launch",launch);if(hash==null)System.clearProperty("opening.local.input-sha256");else System.setProperty("opening.local.input-sha256",hash);loader.close();}
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"coverage-schema-enabled","coverage-control-enabled","profile-enabled","check-material-enabled","writer-w1a-enabled","writer-w1b-enabled","writer-w1c-enabled","writer-w2-enabled","writer-w3-enabled","rehearsal-schema-enabled","rehearsal-write-enabled"})
    void changedActualConfigurationIsRejectedOnExternalResampling(String name){
        var flags=new TreeMap<String,Boolean>();for(String flag:OpeningLocalBootstrapProtocol.FLAGS)flags.put(flag,false);
        var expected=new OpeningLocalBootstrapProtocol.ResolvedConfig(false,false,true,false,flags,"NEW_INTENTS");
        var environment=new MockEnvironment().withProperty("dining.opening.profile-enabled","true");OpeningLocalProfileLoader.configurationMatches(environment,expected);
        environment.setProperty("dining.opening."+name,name.equals("profile-enabled")?"false":"true");
        assertThrows(BizException.class,()->OpeningLocalProfileLoader.configurationMatches(environment,expected));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"server.address","server.port","dining.job.enabled","dining.pay.gateway"})
    void profileLocalSettingsCannotEnableJobsExternalPaymentOrAnotherListener(String key){
        var environment=new MockEnvironment().withProperty("server.address","127.0.0.1").withProperty("server.port","19608")
                .withProperty("dining.job.enabled","false").withProperty("dining.pay.gateway","stub");OpeningLocalProfileLoader.localSettings(environment);
        String changed=switch(key){case "server.address"->"0.0.0.0";case "server.port"->"19609";case "dining.job.enabled"->"true";default->"http";};
        environment.setProperty(key,changed);assertThrows(BizException.class,()->OpeningLocalProfileLoader.localSettings(environment));
        var arguments=new ArrayList<>(List.of("-XX:+DisableAttachMechanism","-jar","/approved.jar"));arguments.addAll(OpeningLocalProfileIssuer.applicationArguments());
        OpeningLocalProfileIssuer.applicationInvocation(arguments);OpeningLocalRuntimeArtifact.invocation(arguments,Map.of(),Path.of("/approved.jar"));
        for(int i=0;i<arguments.size();i++)if(arguments.get(i).startsWith("--"+key+"="))arguments.set(i,"--"+key+"="+changed);
        assertThrows(BizException.class,()->OpeningLocalProfileIssuer.applicationInvocation(arguments));
    }
    @Test void frozenClosureDeduplicatesOnlyIdenticalExpectedFilesAndDetectsRewrittenBytes()throws Exception{
        Path root=temporary.toRealPath();Files.setPosixFilePermissions(root,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));String uid=String.valueOf(Files.getAttribute(root,"unix:uid"));
        Path path=root.resolve("proof.json");Files.writeString(path,"{}");
        var file=OpeningLocalBootstrapFiles.readExpected(root,"proof.json",OpeningCoverageCodec.hash("{}"),uid).file();
        assertEquals(List.of(file),OpeningLocalProfileLoader.distinctFiles(List.of(file,file,file)));
        var conflicting=new OpeningLocalBootstrapFiles.FrozenFile(file.trustedRoot(),file.relativePath(),file.path(),"f".repeat(64),file.bytes(),file.fileKey(),file.modifiedAt());
        assertThrows(BizException.class,()->OpeningLocalProfileLoader.distinctFiles(List.of(file,conflicting)));
        Files.writeString(path,"[]");Files.setLastModifiedTime(path,file.modifiedAt());assertFalse(OpeningLocalBootstrapFiles.unchanged(file,uid));
    }
    @Test void rawPermitsHaveNoProductionSessionFactory(){
        var factories=Arrays.stream(OpeningLocalLaunchSession.class.getDeclaredMethods()).filter(m->m.getName().equals("awaiting")).toList();
        assertEquals(1,factories.size());assertArrayEquals(new Class<?>[]{OpeningLocalProfileLoader.VerifiedProfileLaunch.class},factories.get(0).getParameterTypes());
        for(var constructor:OpeningLocalProfileLoader.VerifiedProfileLaunch.class.getDeclaredConstructors())assertTrue(java.lang.reflect.Modifier.isPrivate(constructor.getModifiers()));
        assertThrows(BizException.class,()->OpeningLocalLaunchSession.awaiting(null));assertThrows(BizException.class,()->new OpeningCoverageEntryGate().install(null));
    }
    @Test void issuerAcceptsOnlyExactMaintenanceInvocation(){
        var jar=Path.of("/approved/package.jar");var valid=List.of("-XX:+DisableAttachMechanism","-jar",jar.toString(),OpeningLocalProfileIssuer.OPTION);
        OpeningLocalProfileIssuer.issuerInvocation(valid,Map.of(),jar);
        for(var args:List.of(List.of("-jar",jar.toString(),OpeningLocalProfileIssuer.OPTION),List.of("-XX:+DisableAttachMechanism","-jar",jar.toString(),OpeningLocalProfileIssuer.OPTION,"--root=/other")))
            assertThrows(BizException.class,()->OpeningLocalProfileIssuer.issuerInvocation(args,Map.of(),jar));
        assertThrows(BizException.class,()->OpeningLocalProfileIssuer.issuerInvocation(valid,Map.of("JAVA_TOOL_OPTIONS","-javaagent:x"),jar));
        assertTrue(OpeningLocalProfileIssuer.requested(new String[]{OpeningLocalProfileIssuer.OPTION}));assertFalse(OpeningLocalProfileIssuer.requested(new String[]{"--server.port=19608"}));
    }
    @Test void releaseFilesAreCreateNewAndSymlinkCannotRedirect()throws Exception{
        var root=temporary.toRealPath();Files.setPosixFilePermissions(root,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));String uid=String.valueOf(Files.getAttribute(root,"unix:uid"));
        OpeningLocalProfileIssuer.durable(root,"record.json","{}",uid);assertEquals("{}",Files.readString(root.resolve("record.json")));
        assertThrows(BizException.class,()->OpeningLocalProfileIssuer.durable(root,"record.json","changed",uid));assertEquals("{}",Files.readString(root.resolve("record.json")));
        Files.createSymbolicLink(root.resolve("alias.json"),root.resolve("record.json"));assertThrows(BizException.class,()->OpeningLocalProfileIssuer.durable(root,"alias.json","changed",uid));
    }
}

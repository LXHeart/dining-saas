package com.dining.saas.module.merchant.service;

import com.dining.saas.common.BizException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.*;

/** Owned-cycle offline entry point. A accepts no SQL, evidence document, control operation or business intent. */
public final class OpeningCoveragePreflightCli {
    private static final Map<String,String> TARGETS=Map.of(
        "dining_saas_opening_cov02001","cov02_reader",
        "dining_saas_opening_cov02_restore001","cov02_restore_reader",
        "dining_saas_opening_cov02_fresh001","cov02_fresh_reader");
    private OpeningCoveragePreflightCli(){}
    static String target(String[] args){
        if(args==null||args.length!=2||!"preflight".equals(args[0])||!TARGETS.containsKey(args[1]))throw new BizException(1000,"COV_INVALID_QUERY");
        return args[1];
    }
    public static void main(String[] args){
        int exit=0;var result=new LinkedHashMap<String,Object>();
        try {
            String database=target(args),password=System.getenv("DINING_COV02_DIAGNOSTIC_PASSWORD"),instance=System.getenv("DINING_COV02_OWNED_SERVER_UUID");
            if(password==null||password.isBlank()||instance==null||instance.isBlank())throw OpeningCoveragePolicy.error("COV_ENVIRONMENT_UNTRUSTED");
            String url="jdbc:mysql://127.0.0.1:3418/"+database+"?useUnicode=true&characterEncoding=UTF-8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true";
            var source=new DriverManagerDataSource(url,TARGETS.get(database),password);var jdbc=new JdbcTemplate(source);
            var actual=jdbc.queryForObject("SELECT @@server_uuid,@@port,@@socket,@@datadir,DATABASE(),CURRENT_USER()",(r,n)->new OpeningCoverageDiagnosticOwner.Target(r.getString(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)));
            if(actual==null||!instance.equals(actual.serverUuid())||actual.port()!=3418||!"/tmp/y2-DEV-SAAS-20261108-01/mysql.sock".equals(actual.socket())||!"/tmp/y2-DEV-SAAS-20261108-01/mysql-data/".equals(actual.dataDirectory())||!database.equals(actual.database())||!(TARGETS.get(database)+"@127.0.0.1").equals(actual.account()))throw OpeningCoveragePolicy.error("COV_ENVIRONMENT_UNTRUSTED");
            new OpeningCoveragePreflight(jdbc,new OpeningCoverageReadTransaction(source),true);
            result.put("status","VALID_EMPTY_NO_DDL");result.put("targetIdentityHash",actual.fingerprint());result.put("database",database);result.put("account",actual.account());
            result.put("schemaFingerprint",OpeningCoveragePolicy.SCHEMA_HASH);result.put("policyFingerprint",OpeningCoveragePolicy.POLICY_HASH);result.put("activationSupported",false);
        }catch(BizException e){exit=1;result.put("status","REJECTED");result.put("code",e.getCode());result.put("reason",e.getMessage());}
        catch(RuntimeException e){exit=1;result.put("status","REJECTED");result.put("code",5000);result.put("reason","COV_STORAGE_UNAVAILABLE");}
        System.out.println(OpeningCoverageCodec.encode(result));System.exit(exit);
    }
}

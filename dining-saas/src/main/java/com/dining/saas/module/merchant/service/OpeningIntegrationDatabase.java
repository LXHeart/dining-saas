package com.dining.saas.module.merchant.service;

import com.dining.saas.config.ProdConfigGuard;
import java.net.URI;
import java.sql.Connection;
import java.util.Arrays;
import java.util.List;
import org.springframework.core.env.Environment;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.check;

/** Explicit loopback-only integration policy; never a substitute for production TLS. */
final class OpeningIntegrationDatabase {
    static final String PREFIX="dining.opening.integration.";
    record Policy(OpeningCoverageDiagnosticOwner.Target target) {
        Policy { OpeningDeploymentAuthority.validateTarget(target); }
    }
    static Policy declaredPolicy(Environment env){
        check(Arrays.asList(env.getActiveProfiles()).equals(List.of("integration")));
        check("integration".equals(env.getProperty("dining.opening.authorization-mode"))&&!ProdConfigGuard.hasLocalLaunchInput(env));
        check("127.0.0.1".equals(env.getProperty("server.address")));
        check("stub".equals(env.getProperty("dining.mini.gateway"))&&"stub".equals(env.getProperty("dining.pay.gateway")));
        var target=new OpeningCoverageDiagnosticOwner.Target(required(env,"server-uuid"),
                Integer.parseInt(required(env,"port")),required(env,"socket"),required(env,"data-directory"),
                required(env,"database"),required(env,"account"));
        var policy=new Policy(target);
        String url=env.getProperty("spring.datasource.url","");
        check(url.startsWith("jdbc:mysql://"));
        var uri=URI.create(url.substring(5));
        check("127.0.0.1".equals(uri.getHost())&&uri.getPort()==target.port()
                &&uri.getRawPath().equals("/"+target.database())&&uri.getRawUserInfo()==null&&uri.getRawFragment()==null);
        return policy;
    }
    private static String required(Environment env,String key){
        String value=env.getProperty(PREFIX+key);check(value!=null&&!value.isBlank());return value;
    }
    /** All driver checks are local getters on the actual borrowed connection. */
    @SuppressWarnings({"unchecked","rawtypes"})
    static void verify(Connection pooled,Policy expected){
        try{
            check(pooled!=null&&expected!=null);
            Class type=Class.forName("com.mysql.cj.jdbc.ConnectionImpl");
            Object physical=pooled.unwrap(type);
            check(physical!=null&&physical.getClass()==type&&!((Connection)physical).isClosed());
            check(Boolean.FALSE.equals(type.getMethod("isProxySet").invoke(physical)));
            check(("127.0.0.1:"+expected.target().port()).equals(type.getMethod("getHostPortPair").invoke(physical)));
            check(expected.target().database().equals(type.getMethod("getDatabase").invoke(physical)));
            Object properties=type.getMethod("getPropertySet").invoke(physical);
            var propertyType=Class.forName("com.mysql.cj.conf.PropertySet");
            var value=Class.forName("com.mysql.cj.conf.RuntimeProperty").getMethod("getValue");
            for(String name:new String[]{"autoReconnect","autoReconnectForPools","reconnectAtTxEnd"})
                check(Boolean.FALSE.equals(value.invoke(propertyType.getMethod("getBooleanProperty",String.class).invoke(properties,name))));
            check("com.mysql.cj.protocol.StandardSocketFactory".equals(value.invoke(
                    propertyType.getMethod("getStringProperty",String.class).invoke(properties,"socketFactory"))));
            Object socks=value.invoke(propertyType.getMethod("getStringProperty",String.class).invoke(properties,"socksProxyHost"));
            check(socks==null||socks.toString().isBlank());
        }catch(Exception|LinkageError failure){throw OpeningLocalBootstrapProtocol.untrusted();}
    }
    private OpeningIntegrationDatabase(){}
}

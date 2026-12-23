package com.dining.saas.config;

import java.lang.reflect.Method;
import java.net.URI;
import java.sql.Connection;
import java.util.Set;
import org.springframework.core.env.Environment;

/** Production only. Connector/J getters below read client memory; they issue no SQL or validation ping. */
public final class ProductionDatabaseTls {
    public static final String PREFIX = "spring.datasource.hikari.data-source-properties.";
    private ProductionDatabaseTls() {}

    /** No password is retained or included in equality, diagnostic output or the installed capability. */
    public record Policy(String sslMode, String trustStoreUrl, String trustStoreType,
                         boolean fallbackToSystemTrustStore, boolean allowPublicKeyRetrieval) {
        public Policy {
            require("VERIFY_IDENTITY".equals(sslMode));
            require(!fallbackToSystemTrustStore && !allowPublicKeyRetrieval);
            require(Set.of("PKCS12", "JKS").contains(trustStoreType));
            try {
                URI uri = URI.create(trustStoreUrl);
                require("file".equals(uri.getScheme()) && uri.getAuthority() == null
                        && uri.getQuery() == null && uri.getFragment() == null
                        && uri.getPath() != null && uri.getPath().startsWith("/") && uri.getPath().length() > 1);
            } catch (RuntimeException failure) { throw rejected(); }
        }
    }

    public static Policy declaredPolicy(Environment environment) {
        require(!environment.getProperty(PREFIX + "trustCertificateKeyStorePassword", "").isBlank());
        String fallback = environment.getProperty(PREFIX + "fallbackToSystemTrustStore", "");
        String publicKey = environment.getProperty(PREFIX + "allowPublicKeyRetrieval", "");
        require("false".equalsIgnoreCase(fallback) && "false".equalsIgnoreCase(publicKey));
        return new Policy(environment.getProperty(PREFIX + "sslMode", ""),
                environment.getProperty(PREFIX + "trustCertificateKeyStoreUrl", ""),
                environment.getProperty(PREFIX + "trustCertificateKeyStoreType", ""), false, false);
    }

    private static final class Driver {
        static final Class<?> TYPE;
        static final Method SESSION, PROPERTIES, SSL, STRING, BOOLEAN, ENUM, VALUE, PROXY;
        static {
            try {
                TYPE = Class.forName("com.mysql.cj.jdbc.ConnectionImpl");
                SESSION = TYPE.getMethod("getSession"); PROPERTIES = TYPE.getMethod("getPropertySet");
                PROXY = TYPE.getMethod("isProxySet");
                SSL = Class.forName("com.mysql.cj.Session").getMethod("isSSLEstablished");
                Class<?> properties = Class.forName("com.mysql.cj.conf.PropertySet");
                STRING = properties.getMethod("getStringProperty", String.class);
                BOOLEAN = properties.getMethod("getBooleanProperty", String.class);
                ENUM = properties.getMethod("getEnumProperty", String.class);
                VALUE = Class.forName("com.mysql.cj.conf.RuntimeProperty").getMethod("getValue");
            } catch (ReflectiveOperationException failure) { throw new ExceptionInInitializerError(failure); }
        }
    }

    /** Verify the actual borrowed connection, never a second connection borrowed for a probe. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Policy verify(Connection pooled, Policy expected) {
        try {
            require(pooled != null && expected != null);
            Object physical = pooled.unwrap((Class) Driver.TYPE);
            require(physical != null && physical.getClass() == Driver.TYPE);
            require(!((Connection) physical).isClosed() && Boolean.FALSE.equals(Driver.PROXY.invoke(physical)));
            Object properties = Driver.PROPERTIES.invoke(physical);
            require(Boolean.TRUE.equals(Driver.SSL.invoke(Driver.SESSION.invoke(physical))));
            Object mode = value(properties, Driver.ENUM, "sslMode");
            require(mode instanceof Enum<?>);
            Policy actual = new Policy(((Enum<?>) mode).name(),
                    (String) value(properties, Driver.STRING, "trustCertificateKeyStoreUrl"),
                    (String) value(properties, Driver.STRING, "trustCertificateKeyStoreType"),
                    (Boolean) value(properties, Driver.BOOLEAN, "fallbackToSystemTrustStore"),
                    (Boolean) value(properties, Driver.BOOLEAN, "allowPublicKeyRetrieval"));
            require(expected.equals(actual));
            for (String property : new String[]{"autoReconnect", "autoReconnectForPools", "reconnectAtTxEnd"})
                require(Boolean.FALSE.equals(value(properties, Driver.BOOLEAN, property)));
            return actual;
        } catch (Exception | LinkageError failure) {
            // Driver exception messages can contain URL/user/configuration values. Never retain their cause.
            throw rejected();
        }
    }

    private static Object value(Object properties, Method accessor, String name) throws ReflectiveOperationException {
        return Driver.VALUE.invoke(accessor.invoke(properties, name));
    }
    private static void require(boolean condition) { if (!condition) throw rejected(); }
    private static IllegalStateException rejected() {
        return new IllegalStateException("Production database TLS identity verification rejected");
    }
}

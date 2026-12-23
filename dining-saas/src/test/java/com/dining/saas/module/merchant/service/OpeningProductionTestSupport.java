package com.dining.saas.module.merchant.service;

import com.dining.saas.config.ProductionDatabaseTls;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Reusable fixture inputs, not a synthetic permit. Tests must let the real production loader install it. */
public final class OpeningProductionTestSupport {
    private OpeningProductionTestSupport() {}
    public static String required(String key) {
        String value=System.getenv(key);
        if(value==null||value.isBlank())throw new IllegalStateException("Missing production test input: "+key);
        return value;
    }
    public static Properties tlsProperties() {
        var properties=new Properties();
        properties.setProperty("sslMode","VERIFY_IDENTITY");
        properties.setProperty("allowPublicKeyRetrieval","false");
        properties.setProperty("fallbackToSystemTrustStore","false");
        properties.setProperty("trustCertificateKeyStoreUrl",required("DINING_AUDIT_TLS_TRUSTSTORE_URL"));
        properties.setProperty("trustCertificateKeyStoreType","PKCS12");
        properties.setProperty("trustCertificateKeyStorePassword",required("DINING_AUDIT_TLS_TRUSTSTORE_PASSWORD"));
        return properties;
    }
    /** Values include secrets: inject directly into Spring, never serialize/log this map. */
    public static Map<String,Object> springProperties() {
        var map=new LinkedHashMap<String,Object>();
        map.put("spring.datasource.url",jdbcUrl());
        map.put("spring.datasource.username",required("DINING_TEST_DB_USERNAME"));
        map.put("spring.datasource.password",required("DINING_TEST_DB_PASSWORD"));
        tlsProperties().forEach((k,v)->map.put(ProductionDatabaseTls.PREFIX+k,v));
        map.put("dining.opening.authorization-mode","production");
        return map;
    }
    /** Expected identity comes only from the runner's registered producer output, never from the tested connection. */
    public static int expectedPort() {
        int port=Integer.parseInt(required("DINING_AUDIT_EXPECTED_PORT"));
        if(port<=1024||port>=65536||java.util.Set.of(3306,33060,3399,3407,3418).contains(port))
            throw new IllegalStateException("Protected or invalid audit target");
        return port;
    }
    public static String expectedSchema() {
        String schema=required("DINING_AUDIT_EXPECTED_SCHEMA");
        if(!schema.matches("[A-Za-z0-9_]+"))throw new IllegalStateException("Invalid expected audit schema");
        return schema;
    }
    public static String expectedUuid() {
        return java.util.UUID.fromString(required("DINING_AUDIT_EXPECTED_UUID")).toString();
    }
    public static String jdbcUrl() {
        String url=required("DINING_AUDIT_JDBC_URL");
        if(!url.startsWith("jdbc:mysql://127.0.0.1:"+expectedPort()+"/"+expectedSchema()+"?"))throw new IllegalStateException("Only isolated audit MySQL is authorized");
        expectedUuid(); // missing registration identity fails before borrowing any connection
        return url;
    }
    public static DriverManagerDataSource source() {
        var source=new DriverManagerDataSource(jdbcUrl(),required("DINING_TEST_DB_USERNAME"),required("DINING_TEST_DB_PASSWORD"));
        source.setConnectionProperties(tlsProperties());return source;
    }
}

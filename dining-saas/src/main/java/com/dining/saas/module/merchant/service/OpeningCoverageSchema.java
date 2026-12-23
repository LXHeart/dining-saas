package com.dining.saas.module.merchant.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

/** Read-only, exact physical validation. The caller must establish the diagnostic mode first. */
final class OpeningCoverageSchema {
    private OpeningCoverageSchema() {}
    static void verify(JdbcTemplate jdbc, JsonNode definition) {
        metadataVisible(jdbc);
        require(definition.isObject() && definition.size()==3);
        require(names(definition).equals(Set.of("opening_coverage_environment","opening_source_coverage","opening_coverage_change")));
        for (var tables=definition.fields();tables.hasNext();) {
            var table=tables.next();String name=table.getKey();JsonNode spec=table.getValue();
            require(jdbc.query("SELECT engine,table_collation FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",
                    (r,n)->r.getString(1)+"/"+r.getString(2),name).equals(List.of("InnoDB/utf8mb4_bin")));
            var seen=new ArrayList<String>();
            jdbc.query("SELECT column_name,ordinal_position,column_type,is_nullable,column_default,extra,generation_expression,character_set_name,collation_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=? ORDER BY ordinal_position",(r,n)->{
                String column=r.getString(1);JsonNode expected=spec.path("columns").get(column);require(expected!=null);
                require(expected.path("ordinal").asInt()==r.getInt(2)&&expected.path("type").asText().equals(r.getString(3))
                        &&expected.path("nullable").asText().equals(r.getString(4))&&r.getObject(5)==null
                        &&"".equals(r.getString(6))&&"".equals(r.getString(7))
                        &&Objects.equals(nullable(expected.path("charset")),r.getString(8))
                        &&Objects.equals(nullable(expected.path("collation")),r.getString(9)));
                seen.add(column);return 0;
            },name);
            require(seen.equals(new ArrayList<>(namesOrdered(spec.path("columns")))));
            var indexes=new LinkedHashMap<String,List<String>>();
            jdbc.query("SELECT index_name,non_unique,seq_in_index,column_name,sub_part,index_type,is_visible,expression FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=? ORDER BY index_name,seq_in_index",(r,n)->{
                String index=r.getString(1);JsonNode expected=spec.path("indexes").get(index);require(expected!=null);
                require(expected.path("nonUnique").asInt()==r.getInt(2)&&r.getObject(5)==null&&"BTREE".equals(r.getString(6))&&"YES".equals(r.getString(7))&&r.getObject(8)==null);
                var cols=indexes.computeIfAbsent(index,k->new ArrayList<>());require(r.getInt(3)==cols.size()+1);cols.add(r.getString(4));return 0;
            },name);
            require(indexes.keySet().equals(names(spec.path("indexes"))));
            for(var index:indexes.entrySet()) {
                var expected=new ArrayList<String>();spec.path("indexes").path(index.getKey()).path("columns").forEach(c->expected.add(c.asText()));
                require(index.getValue().equals(expected));
            }
            require(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name=? AND constraint_type NOT IN ('PRIMARY KEY','UNIQUE')",Integer.class,name)==0);
            require(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND event_object_table=?",Integer.class,name)==0);
        }
        OpeningWriterSchema.verify(jdbc);
        require(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND event_object_table='opening_source_revision'",Integer.class)==0);
    }
    static final Set<String> METADATA_TABLES=Set.of("opening_coverage_environment","opening_source_coverage","opening_coverage_change","opening_source_revision");
    static void metadataVisible(JdbcTemplate jdbc){
        String grantee=jdbc.queryForObject("SELECT CONCAT(QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',1)),'@',QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',-1)))",String.class);
        if(!"NONE".equals(jdbc.queryForObject("SELECT CURRENT_ROLE()",String.class)))throw OpeningCoveragePolicy.error("COV_METADATA_NOT_OBSERVABLE");
        var global=jdbc.queryForList("SELECT privilege_type FROM information_schema.user_privileges WHERE grantee=?",String.class,grantee);
        var schema=jdbc.queryForList("SELECT privilege_type FROM information_schema.schema_privileges WHERE grantee=? AND table_schema=DATABASE()",String.class,grantee);
        var tables=jdbc.queryForList("SELECT table_name FROM information_schema.table_privileges WHERE grantee=? AND table_schema=DATABASE() AND privilege_type='TRIGGER'",String.class,grantee);
        if(!global.contains("TRIGGER")&&!schema.contains("TRIGGER")&&!tables.containsAll(METADATA_TABLES))throw OpeningCoveragePolicy.error("COV_METADATA_NOT_OBSERVABLE");
    }
    static void diagnosticPrivileges(JdbcTemplate jdbc){
        metadataVisible(jdbc);
        String who=jdbc.queryForObject("SELECT CONCAT(QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',1)),'@',QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',-1)))",String.class);
        String db=jdbc.queryForObject("SELECT DATABASE()",String.class);
        var globals=jdbc.queryForList("SELECT privilege_type,is_grantable FROM information_schema.user_privileges WHERE grantee=?",who);
        for(var row:globals)if(!"USAGE".equals(row.get("PRIVILEGE_TYPE"))||!"NO".equals(row.get("IS_GRANTABLE")))throw OpeningCoveragePolicy.error("COV_ENVIRONMENT_UNTRUSTED");
        var schemas=jdbc.queryForList("SELECT table_schema,privilege_type,is_grantable FROM information_schema.schema_privileges WHERE grantee=?",who);
        for(var row:schemas)if(!db.equals(row.get("TABLE_SCHEMA"))||!"SELECT".equals(row.get("PRIVILEGE_TYPE"))||!"NO".equals(row.get("IS_GRANTABLE")))throw OpeningCoveragePolicy.error("COV_ENVIRONMENT_UNTRUSTED");
        var columns=jdbc.queryForList("SELECT table_schema,table_name,column_name,privilege_type,is_grantable FROM information_schema.column_privileges WHERE grantee=?",who);
        for(var row:columns)if(!db.equals(row.get("TABLE_SCHEMA"))||!"SELECT".equals(row.get("PRIVILEGE_TYPE"))||!"NO".equals(row.get("IS_GRANTABLE")))throw OpeningCoveragePolicy.error("COV_ENVIRONMENT_UNTRUSTED");
        var tables=jdbc.queryForList("SELECT table_schema,table_name,privilege_type,is_grantable FROM information_schema.table_privileges WHERE grantee=?",who);
        for(var row:tables)if(!db.equals(row.get("TABLE_SCHEMA"))||!METADATA_TABLES.contains(row.get("TABLE_NAME"))||!"TRIGGER".equals(row.get("PRIVILEGE_TYPE"))||!"NO".equals(row.get("IS_GRANTABLE")))throw OpeningCoveragePolicy.error("COV_ENVIRONMENT_UNTRUSTED");
    }
    private static String nullable(JsonNode node){return node.isNull()?null:node.asText();}
    private static Set<String> names(JsonNode node){return new HashSet<>(namesOrdered(node));}
    private static List<String> namesOrdered(JsonNode node){var out=new ArrayList<String>();node.fieldNames().forEachRemaining(out::add);return out;}
    private static void require(boolean condition){if(!condition)throw new IllegalStateException("COV_SCHEMA_INVALID");}
}

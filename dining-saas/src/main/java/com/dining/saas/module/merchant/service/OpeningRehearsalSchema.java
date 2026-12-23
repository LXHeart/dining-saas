package com.dining.saas.module.merchant.service;

import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.io.IOException;
import java.util.*;

/** Startup is read-only; disabled simulation storage does not inspect new tables. */
final class OpeningRehearsalSchema {
    static void verify(JdbcTemplate jdbc) {
        try(var stream=OpeningRehearsalSchema.class.getResourceAsStream("/opening-rehearsal-schema.json")) {
            if(stream==null)throw new IllegalStateException("Missing rehearsal schema descriptor");
            var expected=new ObjectMapper().readTree(stream);
            for(var tables=expected.fields();tables.hasNext();) {
                var entry=tables.next();String table=entry.getKey();var spec=entry.getValue();
                require(jdbc.query("SELECT CONCAT(engine,'/',table_collation) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",(r,n)->r.getString(1),table).equals(List.of("InnoDB/utf8mb4_bin")));
                var names=new HashSet<String>();
                jdbc.query("SELECT column_name,column_type,is_nullable,extra,generation_expression,column_default,character_set_name,collation_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=?",(r,n)->{
                    String name=r.getString(1);names.add(name);JsonNode c=spec.path("columns").get(name);require(c!=null);
                    require(c.path("type").asText().equals(r.getString(2))&&c.path("nullable").asText().equals(r.getString(3))&&r.getString(4).isEmpty()&&r.getString(5).isEmpty()&&r.getObject(6)==null
                            &&Objects.equals(c.path("charset").isNull()?null:c.path("charset").asText(),r.getString(7))&&Objects.equals(c.path("collation").isNull()?null:c.path("collation").asText(),r.getString(8)));return 0;
                },table);
                require(names.size()==spec.path("columns").size());var actual=new TreeMap<String,List<String>>();
                jdbc.query("SELECT index_name,non_unique,seq_in_index,column_name,sub_part,index_type,is_visible FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=? ORDER BY index_name,seq_in_index",(r,n)->{
                    String name=r.getString(1);var i=spec.path("indexes").get(name);require(i!=null&&i.path("nonUnique").asInt()==r.getInt(2)&&r.getObject(5)==null&&r.getString(6).equals("BTREE")&&r.getString(7).equals("YES"));
                    var cols=actual.computeIfAbsent(name,k->new ArrayList<>());require(r.getInt(3)==cols.size()+1);cols.add(r.getString(4));return 0;
                },table);
                require(actual.size()==spec.path("indexes").size());for(var index:actual.entrySet()){var cols=spec.path("indexes").path(index.getKey()).path("columns");require(cols.size()==index.getValue().size());for(int i=0;i<cols.size();i++)require(cols.get(i).asText().equals(index.getValue().get(i)));}
                require(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name=? AND constraint_type NOT IN ('PRIMARY KEY','UNIQUE')",Integer.class,table)==0);
                require(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND event_object_table=?",Integer.class,table)==0);
            }
        } catch(IOException ex) { throw new IllegalStateException("Cannot read rehearsal schema",ex); }
        require(jdbc.queryForObject("SELECT COUNT(*) FROM opening_request WHERE operation NOT IN ('PROFILE_SAVE','CHECK_RUN','MATERIAL_ADD','TRIAL_CREATE','TRIAL_STEP')",Long.class)==0);
    }
    private static void require(boolean valid) { if(!valid)throw new IllegalStateException("Rehearsal schema is missing or incompatible"); }
}

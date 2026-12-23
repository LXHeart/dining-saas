package com.dining.saas.module.merchant.service;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

/** Read-only startup precondition. Disabled writers never call this or require v420 tables. */
final class OpeningWriterSchema {
    private record Column(String type,String nullable,String extra,String expression,Object value,String charset,String collation){}
    static void verify(JdbcTemplate jdbc){
        String table="opening_source_revision";
        var engine=jdbc.query("SELECT engine,table_collation FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?",(r,n)->r.getString(1)+"/"+r.getString(2),table);
        require(engine.equals(List.of("InnoDB/utf8mb4_bin")));
        Map<String,Column> actual=new HashMap<>();
        jdbc.query("SELECT column_name,column_type,is_nullable,extra,generation_expression,column_default,character_set_name,collation_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=?",(r,n)->{actual.put(r.getString(1),new Column(r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getObject(6),r.getString(7),r.getString(8)));return 0;},table);
        Map<String,String> types=Map.of("merchant_id","bigint","scope_type","varchar(8)","scope_id","bigint","domain","varchar(16)","revision","bigint","updated_at","datetime(3)");
        require(actual.keySet().equals(types.keySet()));
        for(var e:types.entrySet()){
            var c=actual.get(e.getKey());boolean text=e.getValue().startsWith("varchar");
            require(c.type.equals(e.getValue())&&c.nullable.equals("NO")&&c.extra.isEmpty()&&c.expression.isEmpty()&&c.value==null
                    &&Objects.equals(c.charset,text?"ascii":null)&&Objects.equals(c.collation,text?"ascii_bin":null));
        }
        var index=jdbc.query("SELECT index_name,non_unique,seq_in_index,column_name,sub_part,index_type,is_visible FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=? ORDER BY index_name,seq_in_index",(r,n)->{
            require("PRIMARY".equals(r.getString(1))&&r.getInt(2)==0&&r.getObject(5)==null&&"BTREE".equals(r.getString(6))&&"YES".equals(r.getString(7)));return r.getInt(3)+":"+r.getString(4);
        },table);
        require(index.equals(List.of("1:merchant_id","2:scope_type","3:scope_id","4:domain")));
        require(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema=DATABASE() AND table_name=? AND constraint_type NOT IN ('PRIMARY KEY','UNIQUE')",Integer.class,table)==0);
    }
    private static void require(boolean valid){if(!valid)throw new IllegalStateException("Opening writer source schema is missing or incompatible");}
}

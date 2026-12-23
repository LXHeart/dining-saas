package com.dining.saas.module.merchant.service;

import java.nio.file.Path;

/** JDK-only OS identity probe for the external local collector. Never prints process arguments or credentials. */
public final class OpeningLocalProcessIdentity {
    record Identity(String pid,String parentPid,long startedAt,String executable) {}
    static Identity read(long pid)throws Exception{
        if(pid<=0)throw new IllegalArgumentException();
        var process=ProcessHandle.of(pid).orElseThrow();var before=identity(process);var after=identity(process);
        if(!process.isAlive()||!before.equals(after))throw new IllegalStateException();return before;
    }
    private static Identity identity(ProcessHandle process)throws Exception{
        var info=process.info();return new Identity(Long.toString(process.pid()),process.parent().map(p->Long.toString(p.pid())).orElse(null),
                info.startInstant().orElseThrow().toEpochMilli(),Path.of(info.command().orElseThrow()).toRealPath().toString());
    }
    private static String quote(String text){
        if(text==null)return "null";var out=new StringBuilder("\"");
        for(char c:text.toCharArray()){
            if(c=='"'||c=='\\')out.append('\\').append(c);
            else if(c<32)out.append(String.format("\\u%04x",(int)c));else out.append(c);
        }return out.append('"').toString();
    }
    public static void main(String[] args){
        try{
            if(args.length!=1||!args[0].matches("[1-9][0-9]*"))throw new IllegalArgumentException();
            var id=read(Long.parseLong(args[0]));
            System.out.print("{\"pid\":"+quote(id.pid)+",\"parentPid\":"+quote(id.parentPid)+",\"startedAt\":"+id.startedAt+",\"executable\":"+quote(id.executable)+"}");
        }catch(Exception failure){System.err.print("LOCAL_PROCESS_IDENTITY_UNAVAILABLE");System.exit(2);}
    }
    private OpeningLocalProcessIdentity(){}
}

package com.dining.saas.module.merchant.service;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.Set;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;

/** Length-delimited inherited-pipe frames. Delimiter bytes are not part of canonical JSON or its hash. */
final class OpeningLocalLaunchFrames {
    static final String PREFIX="OPENING-LOCAL/1 ";
    private static final Set<String> TYPES=Set.of("INPUT","HELLO","ACK","HEARTBEAT");
    record Frame(String type,String json) {}
    static Frame read(InputStream input)throws IOException{
        var header=new StringBuilder();int ch;
        while((ch=input.read())!='\n'){
            check(ch>=32&&ch<=126&&header.length()<80);header.append((char)ch);
        }
        String line=header.toString();check(line.startsWith(PREFIX));
        String[] parts=line.substring(PREFIX.length()).split(" ",-1);check(parts.length==2&&TYPES.contains(parts[0]));
        decimal(parts[1],false);long size=Long.parseLong(parts[1]);check(size<=MAX_BYTES);
        byte[] bytes=input.readNBytes((int)size);check(bytes.length==size&&input.read()=='\n');
        String json=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        check(!json.startsWith("\ufeff"));return new Frame(parts[0],json);
    }
    static void write(OutputStream output,String type,String json)throws IOException{
        check(TYPES.contains(type)&&json!=null);byte[] bytes=json.getBytes(StandardCharsets.UTF_8);check(bytes.length>0&&bytes.length<=MAX_BYTES);
        synchronized(output){
            output.write((PREFIX+type+" "+bytes.length+"\n").getBytes(StandardCharsets.US_ASCII));
            output.write(bytes);output.write('\n');output.flush();
            if(output instanceof PrintStream stream)check(!stream.checkError());
        }
    }
    private OpeningLocalLaunchFrames(){}
}

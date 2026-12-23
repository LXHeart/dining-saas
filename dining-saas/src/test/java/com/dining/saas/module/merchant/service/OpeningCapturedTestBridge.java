package com.dining.saas.module.merchant.service;

/** Test-only access for pre-existing direct owner protocol probes; never a deployment permit. */
public final class OpeningCapturedTestBridge {
    private OpeningCapturedTestBridge() {}
    public static void resource(OpeningWriterTx writer,long tenant,long shop,String... domains){writer.capture(tenant,shop,domains);}
    /** Direct protocol fixture: actual gate/lease/owner; current business authorization remains in the supplied work. */
    public static <T>T resourceCommand(OpeningWriterTx writer,java.util.function.Supplier<T> work){
        return writer.command(OpeningWriterTx.Command.UPDATE,()->{writer.authorizeCreationHistory();return null;},work,()->{});
    }
}

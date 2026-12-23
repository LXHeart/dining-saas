package com.dining.saas.module.merchant.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import java.sql.Connection;
import java.util.*;
import static com.dining.saas.module.merchant.service.OpeningCoverageCodec.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocol.*;

/** A transaction-bound creation query plan; only an active lease and its own loaded attachment can create one. */
final class OpeningCreationAccess {
    static final String TENANT="PlatformMerchantService.onboard",SHOP="ShopResourceService.create";
    static Plan prepare(OpeningLocalLaunchBundle bundle,OpeningDeploymentAuthority.WritePermit lease,JdbcTemplate jdbc,String entry,long tenant,Long shop){
        check(bundle!=null&&lease!=null&&entry!=null&&bundle.writePermit!=null&&bundle.creation!=null);
        check(lease.identity().equals(hash(encode(bundle.writePermit))));
        check(entry.equals(TENANT)?bundle.config.writerFlags().get("W1B")||bundle.config.writerFlags().get("W2"):
                entry.equals(SHOP)&&bundle.config.writerFlags().get("W1A"));
        check(OpeningCreationSchemaBinding.canCreate(bundle.creation));
        var physical=OpeningLocalConnectionBinding.write(jdbc,lease,entry);
        return new Plan(lease,jdbc,entry,tenant,shop,bundle.creation,physical);
    }
    /** Production uses the entire verified live schema; no local evidence or absent-group claims. */
    static Plan prepareProduction(OpeningDeploymentAuthority.WritePermit lease,JdbcTemplate jdbc,String entry,long tenant,Long shop){
        var physical=OpeningLocalConnectionBinding.write(jdbc,lease,entry);
        return new Plan(lease,jdbc,entry,tenant,shop,OpeningCreationSchemaBinding.DESCRIPTORS,physical);
    }
    private static List<OpeningCreationSchemaBinding.Descriptor> liveDescriptors(OpeningCreationSchemaBinding.Binding binding){
        check(OpeningCreationSchemaBinding.canCreate(binding));
        var live=new ArrayList<OpeningCreationSchemaBinding.Descriptor>();
        for(int i=0;i<binding.groups().size();i++)if(binding.groups().get(i).mode().equals("LIVE_QUERY"))live.add(OpeningCreationSchemaBinding.DESCRIPTORS.get(i));
        return List.copyOf(live);
    }
    static final class Plan {
        private final OpeningDeploymentAuthority.WritePermit lease;
        private final JdbcTemplate jdbc;
        private final String entry;
        private final long tenant;
        private final Long shop;
        private final Object resource;
        private final Connection connection;
        private final Thread thread;
        private final List<OpeningCreationSchemaBinding.Descriptor> queries;
        private final OpeningLocalConnectionBinding physical;
        private boolean used,finished,failed;
        private Plan(OpeningDeploymentAuthority.WritePermit lease,JdbcTemplate jdbc,String entry,long tenant,Long shop,OpeningCreationSchemaBinding.Binding binding,OpeningLocalConnectionBinding physical){
            this(lease,jdbc,entry,tenant,shop,liveDescriptors(binding),physical);
        }
        private Plan(OpeningDeploymentAuthority.WritePermit lease,JdbcTemplate jdbc,String entry,long tenant,Long shop,List<OpeningCreationSchemaBinding.Descriptor> queries,OpeningLocalConnectionBinding physical){
            OpeningLocalBootstrapProtocol.check(lease!=null&&jdbc!=null&&jdbc.getDataSource()!=null&&tenant>0&&entry!=null&&physical!=null);
            OpeningLocalBootstrapProtocol.check(entry.equals(TENANT)?shop==null:entry.equals(SHOP)&&shop!=null&&shop>0);
            this.lease=lease;this.jdbc=jdbc;this.entry=entry;this.tenant=tenant;this.shop=shop;this.physical=physical;thread=Thread.currentThread();
            resource=TransactionSynchronizationManager.getResource(jdbc.getDataSource());OpeningLocalBootstrapProtocol.check(resource instanceof ConnectionHolder);
            connection=((ConnectionHolder)resource).getConnection();
            this.queries=List.copyOf(queries);check();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                @Override public void beforeCommit(boolean readOnly){check();OpeningLocalBootstrapProtocol.check(finished&&!readOnly);}
                @Override public void afterCompletion(int status){failed=true;}
            });
        }
        void check(){
            try{
                OpeningLocalBootstrapProtocol.check(!failed&&Thread.currentThread()==thread&&TransactionSynchronizationManager.isActualTransactionActive()
                        &&!TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                        &&Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),Connection.TRANSACTION_READ_COMMITTED)
                        &&TransactionSynchronizationManager.getResource(jdbc.getDataSource())==resource&&((ConnectionHolder)resource).getConnection()==connection);
                lease.check(entry);
                physical.verify();
            }catch(RuntimeException e){failed=true;throw e;}
        }
        List<OpeningCreationSchemaBinding.Query> begin(JdbcTemplate actual,long tenant,Long shop){
            try{
                check();OpeningLocalBootstrapProtocol.check(!used&&actual==jdbc&&this.tenant==tenant&&Objects.equals(this.shop,shop));used=true;
                return queries.stream().flatMap(d->(shop==null?d.tenantQueries():d.shopQueries()).stream()).toList();
            }catch(RuntimeException e){failed=true;throw e;}
        }
        void failed(){failed=true;}
        void finish(){check();OpeningLocalBootstrapProtocol.check(used&&!finished);finished=true;}
    }
    private OpeningCreationAccess(){}
}

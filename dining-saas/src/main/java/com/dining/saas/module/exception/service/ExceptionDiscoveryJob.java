package com.dining.saas.module.exception.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.dining.saas.module.exception.service.ExceptionStore.n;

/** Same-process, bounded durable anti-join recovery; financial writes never depend on projection availability. */
@Component @Slf4j
public class ExceptionDiscoveryJob {
    private final ExceptionSourceService sources;private final ExceptionCaseService cases;private final ExceptionNotificationService notices;private final AtomicBoolean running=new AtomicBoolean();private final java.util.Map<String,Long> after=new java.util.HashMap<>();
    public ExceptionDiscoveryJob(ExceptionSourceService sources,ExceptionCaseService cases,ExceptionNotificationService notices){this.sources=sources;this.cases=cases;this.notices=notices;}
    @Scheduled(fixedDelayString="${app.exception.scan-delay-ms:30000}",initialDelayString="${app.exception.scan-initial-delay-ms:30000}")
    public void run(){
        if(!running.compareAndSet(false,true))return;
        try {
            for(String type:List.of("REFUND_PLAN","WX_NOTIFY","ASSET_ADJUSTMENT")) {
                var page=sources.undiscovered(type,100,null,after.getOrDefault(type,0L));
                if(page.isEmpty()){after.put(type,0L);continue;}
                for(var row:page)try{cases.discover(n(row,"merchant_id"),type,n(row,"id"));}
                catch(RuntimeException failure){log.warn("exception source projection failed type={} sourceId={} cause={}",type,n(row,"id"),failure.getClass().getSimpleName());}
                after.put(type,page.size()<100?0L:n(page.get(page.size()-1),"id"));
            }
            notices.routePending();notices.dispatch();
        }finally{running.set(false);}
    }
}

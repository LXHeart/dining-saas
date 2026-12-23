package com.dining.saas.module.order.service;

import com.dining.saas.common.*;
import com.dining.saas.config.JacksonConfig;
import com.dining.saas.idempotent.IdempotentAspect;
import com.dining.saas.module.order.controller.MiniOrderController;
import com.dining.saas.module.order.entity.Order;
import com.dining.saas.security.*;
import com.fasterxml.jackson.databind.*;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** The mapper is a Spring bean with the production JacksonConfig, not an unconfigured ObjectMapper. */
class OrderQuoteCompatibilityTest {
    static final ApplicationContextRunner CONTEXT = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class)).withUserConfiguration(JacksonConfig.class);

    // Frozen old record layout / overloads copied from the task input-source/OrderService.java.
    record LegacyRequest(String sessionNo, Long shopId, Long tableId, Long sessionId, Long memberId,
                         List<OrderService.Line> items, long usePoint, boolean useStored, String couponNo, String remark) {
        LegacyRequest(Long shopId,Long tableId,Long sessionId,Long memberId,List<OrderService.Line> items,
                      long usePoint,boolean useStored,String remark) {
            this(null,shopId,tableId,sessionId,memberId,items,usePoint,useStored,null,remark);
        }
        static LegacyRequest forMini(String sessionNo,Long memberId,List<OrderService.Line> items,
                                     long usePoint,boolean useStored,String couponNo,String remark) {
            return new LegacyRequest(sessionNo,null,null,null,memberId,items,usePoint,useStored,couponNo,remark);
        }
    }
    @AfterEach void clear(){UserContext.clear();RequestContextHolder.resetRequestAttributes();}
    static IdempotentAspect aspect(ObjectMapper mapper) {
        return new IdempotentAspect(null,null,null,mapper,null,null);
    }
    static ProceedingJoinPoint point(Object request) throws Exception {
        var p=mock(ProceedingJoinPoint.class);when(p.getArgs()).thenReturn(new Object[]{request});
        var signature=mock(MethodSignature.class);when(signature.getMethod()).thenReturn(MiniOrderController.class.getMethod("create",OrderService.CreateRequest.class));
        when(p.getSignature()).thenReturn(signature);return p;
    }
    static String hash(ObjectMapper mapper,Object request) throws Exception {
        return ReflectionTestUtils.invokeMethod(aspect(mapper),"requestHash",point(request));
    }
    @Test void actualSpringMapperPreservesOldBytesHashesNullsFactoriesAndProofInclusion() {
        CONTEXT.run(context->{
            ObjectMapper mapper=context.getBean(ObjectMapper.class);
            assertTrue(mapper.getRegisteredModuleIds().contains("long-id-as-string"));
            var user=new CurrentUser();user.setUserId(101L);UserContext.set(user);
            var items=List.of(new OrderService.Line(9007199254740993L,null,List.of(13L,17L),2));
            var old=LegacyRequest.forMini("S-EXAMPLE",null,items,0,false,"",null);
            var changed=OrderService.CreateRequest.forMini("S-EXAMPLE",null,items,0,false,"",null);
            var explicitNull=new OrderService.CreateRequest("S-EXAMPLE",null,null,null,null,items,0,false,"",null,null);
            assertEquals(mapper.writeValueAsString(old),mapper.writeValueAsString(changed));
            assertEquals(mapper.writeValueAsString(old),mapper.writeValueAsString(explicitNull));
            assertEquals(hash(mapper,old),hash(mapper,changed));
            assertEquals("4ac583347fd53b07be1d656c77d93ef8",hash(mapper,changed));
            assertEquals(changed,mapper.readValue(mapper.writeValueAsString(old),OrderService.CreateRequest.class));
            var newProof=new OrderService.CreateRequest("S-EXAMPLE",null,null,null,null,items,0,false,"",null,"q1.EXAMPLE.PURPOSELY_NOT_VALID_MAC");
            var empty=new OrderService.CreateRequest("S-EXAMPLE",null,null,null,null,items,0,false,"",null,"");
            assertEquals("f95e5bbf1394b6c721b19e402152878c",hash(mapper,newProof));
            assertEquals("5f78ee80b7478c4886d2103828a3a81b",hash(mapper,empty));
            assertNotEquals(hash(mapper,newProof),hash(mapper,empty));
            var staffItems=List.of(new OrderService.Line(9L,1));
            var oldStaff=new LegacyRequest(5L,6L,7L,8L,staffItems,0,true,"少辣");
            var staff=new OrderService.CreateRequest(5L,6L,7L,8L,staffItems,0,true,"少辣");
            assertEquals(mapper.writeValueAsString(oldStaff),mapper.writeValueAsString(staff));
            assertEquals("a2566d137b2af04702a41e73f8df187c",hash(mapper,staff));
            assertEquals(staff,OrderService.CreateRequest.forStaff(5L,6L,7L,8L,staffItems,0,true,"少辣"));
            var allNull=new LegacyRequest(null,null,null,null,null,null,0,false,null,null);
            assertEquals(mapper.writeValueAsString(allNull),mapper.writeValueAsString(new OrderService.CreateRequest(null,null,null,null,null,null,0,false,null,null)));
            assertThrows(Exception.class,()->mapper.readValue(mapper.writeValueAsString(changed).replace("\"usePoint\":0","\"payAmount\":1,\"usePoint\":0"),OrderService.CreateRequest.class));
            System.out.println("JACKSON_LEGACY_CAPTURE="+mapper.writeValueAsString(old));
            System.out.println("JACKSON_STAFF_CAPTURE="+mapper.writeValueAsString(oldStaff));
        });
    }
    @Test void realControllerPreservesProofBindsMemberAndUnionReplaysBothEnvelopes() {
        CONTEXT.run(context->{
            ObjectMapper mapper=context.getBean(ObjectMapper.class);
            var service=mock(OrderService.class);var controller=new MiniOrderController(service,null);
            var user=new CurrentUser();user.setUserId(101L);user.setTokenType(TokenType.CUSTOMER);user.setMemberId(201L);UserContext.set(user);
            var http=new MockHttpServletRequest();http.addHeader("Idempotency-Key","K");RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(http));
            var request=new OrderService.CreateRequest("S1",null,null,null,999L,List.of(new OrderService.Line(10L,1)),0,false,null,"x","proof");
            var rejected=OrderQuoteProof.Rejected.of("K","proof","QUOTE_CHANGED",List.of());
            when(service.createMini(any(),eq("K"))).thenReturn(rejected);
            var result=controller.create(request);
            var capture=org.mockito.ArgumentCaptor.forClass(OrderService.CreateRequest.class);verify(service).createMini(capture.capture(),eq("K"));
            assertEquals(201L,capture.getValue().memberId());assertEquals("proof",capture.getValue().quoteProof());
            assertEquals(3014,result.getCode());
            var point=point(request);var aspect=aspect(mapper);
            JavaType type=ReflectionTestUtils.invokeMethod(aspect,"returnType",point);
            Result<?> recovered=ReflectionTestUtils.invokeMethod(aspect,"deserialize","K",mapper.writeValueAsString(result),type);
            assertEquals("ORDER_QUOTE_REJECTED",((Map<?,?>)recovered.getData()).get("kind"));
            assertEquals(mapper.readTree(mapper.writeValueAsString(result)),mapper.readTree(mapper.writeValueAsString(recovered)));
            Order order=new Order();order.setOrderNo("OLD-ORDER");order.setPayAmount(100L);order.setId(9007199254740993L);
            Result<Order> legacy=Result.ok(order);
            Result<?> recoveredOrder=ReflectionTestUtils.invokeMethod(aspect,"deserialize","K",mapper.writeValueAsString(legacy),type);
            assertEquals("OLD-ORDER",((Map<?,?>)recoveredOrder.getData()).get("orderNo"));
            assertEquals(mapper.readTree(mapper.writeValueAsString(legacy)),mapper.readTree(mapper.writeValueAsString(recoveredOrder)));
        });
    }
}

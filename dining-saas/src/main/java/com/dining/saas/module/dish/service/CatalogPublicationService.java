package com.dining.saas.module.dish.service;

import com.dining.saas.common.BizException;
import com.dining.saas.module.dish.dto.CatalogCommandInput;
import com.dining.saas.module.merchant.service.OpeningMenuWriterTx;
import com.dining.saas.security.*;
import com.dining.saas.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.Map;

/** No outer transaction: the typed MENU writer is the sole physical publication owner. */
@Service @RequiredArgsConstructor
public class CatalogPublicationService {
    private final OpeningMenuWriterTx writer;
    private final CatalogCommandStore receipts;
    private final ShopScopeResolver scopes;
    private final CatalogAccess access;
    public Map<String,Object> createCategory(CatalogCommandInput.Category input){return writer.createCategoryCommand(input);}
    public Map<String,Object> publish(CatalogCommandInput.DishPublish input){return writer.publish(input);}
    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Map<String,Object> request(String operation,String requestId){
        if(!operation.equals("CATEGORY_CREATE")&&!operation.equals("DISH_PUBLISH"))throw new BizException(1000,"请求类型不合法");
        var scope=scopes.requireWrite("dish:price:edit");
        var result=receipts.find(TenantContext.getTenantId(),UserContext.getUserId(),operation,requestId);
        if(result==null)throw new BizException(404,"未找到已提交结果，请核对原请求");
        access.shop(scope,result.shopId(),false);return result.result();
    }
}

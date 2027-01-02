package com.adx.ecommerce;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {
    private final MerchantAuthInterceptor merchantAuthInterceptor;

    public WebConfig(MerchantAuthInterceptor merchantAuthInterceptor) {
        this.merchantAuthInterceptor = merchantAuthInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(merchantAuthInterceptor)
                .addPathPatterns("/merchant/**")
                // 登录页与注册页必须在拦截范围之外，否则未登录用户永远进不去，形成死锁
                .excludePathPatterns("/merchant/login", "/merchant/register");
    }
}

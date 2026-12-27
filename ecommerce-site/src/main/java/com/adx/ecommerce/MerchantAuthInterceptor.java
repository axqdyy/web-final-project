package com.adx.ecommerce;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class MerchantAuthInterceptor implements HandlerInterceptor {
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        SessionUser user = (SessionUser) request.getSession().getAttribute("ecoUser");
        if (user == null) {
            response.sendRedirect("/merchant/login");
            return false;
        }
        if (!"MERCHANT".equals(user.role())) {
            response.sendError(403, "该页面仅对商家开放");
            return false;
        }
        return true;
    }

    public record SessionUser(long id, String username, String displayName, String role, String userUid) {
    }
}

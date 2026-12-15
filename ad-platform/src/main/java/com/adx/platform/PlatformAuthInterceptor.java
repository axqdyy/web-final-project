package com.adx.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class PlatformAuthInterceptor implements HandlerInterceptor {
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        SessionUser user = (SessionUser) request.getSession().getAttribute("platformUser");
        String uri = request.getRequestURI();
        if (user == null) {
            response.sendRedirect("/login?next=" + uri);
            return false;
        }
        boolean allowed = switch (user.role()) {
            case "ADMIN" -> uri.startsWith("/admin");
            case "ADVERTISER" -> uri.startsWith("/advertiser");
            case "PUBLISHER" -> uri.startsWith("/publisher");
            default -> false;
        };
        if (!allowed) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "当前角色无权访问该页面");
            return false;
        }
        return true;
    }

    public record SessionUser(long id, String username, String displayName, String role,
                              String memberRef, String memberName) {
    }
}

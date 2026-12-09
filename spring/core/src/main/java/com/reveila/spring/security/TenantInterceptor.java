package com.reveila.spring.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import com.reveila.spring.model.jpa.User;

@Component
public class TenantInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull Object handler) {

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        User user = resolveUser(auth);
        if (user != null && user.getOrg() != null) {
            TenantContext.setTenantId(user.getOrg().getId());
        }
        return true;
    }

    @Override
    public void afterCompletion(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull Object handler,
            @Nullable Exception ex) {

        TenantContext.clear();
    }

    private User resolveUser(@Nullable Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) {
            return null;
        }
        Object principal = auth.getPrincipal();
        if (principal instanceof User directUser) {
            return directUser;
        }
        if (principal instanceof ReveilaUserPrincipal reveilaPrincipal) {
            return reveilaPrincipal.getReveilaUser();
        }
        return null;
    }
}

package com.docharbor.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class ClientAddressFilter extends OncePerRequestFilter {
    private final ClientAddressResolver resolver;
    public ClientAddressFilter(ClientAddressResolver resolver) { this.resolver = resolver; }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        request.setAttribute(ClientAddressResolver.ATTRIBUTE, resolver.resolve(request));
        chain.doFilter(request, response);
    }
}

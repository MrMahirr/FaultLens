package com.faultlens.api.security;

import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;

/**
 * Runs the rest of a request as one caller in one project. The scope is bound to the thread only
 * while the chain runs, so it cannot reach the next request served by that thread.
 *
 * <p>An asynchronous request is finished on another thread by a second (ASYNC) dispatch, on which
 * the authentication filters do not run again. Caller and scope are therefore kept on the request,
 * and {@link #resume} re-enters them: that dispatch continues a request that was already checked.
 */
final class ProjectScopedChain {
    private static final String SCOPE_ATTRIBUTE = ProjectScopedChain.class.getName() + ".scope";
    /** Where the stateless security chain looks for the caller when a request is dispatched again. */
    private static final SecurityContextRepository CONTEXTS = new RequestAttributeSecurityContextRepository();

    private ProjectScopedChain() {
    }

    static void proceed(Authentication caller, TenantScope scope, HttpServletRequest request,
                        HttpServletResponse response, FilterChain chain) throws IOException, ServletException {
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(caller);
        SecurityContextHolder.setContext(context);
        CONTEXTS.saveContext(context, request, response);
        request.setAttribute(SCOPE_ATTRIBUTE, scope);
        run(scope, request, response, chain);
    }

    static void resume(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (request.getAttribute(SCOPE_ATTRIBUTE) instanceof TenantScope scope) {
            run(scope, request, response, chain);
        } else {
            chain.doFilter(request, response);
        }
    }

    private static void run(TenantScope scope, HttpServletRequest request, HttpServletResponse response,
                            FilterChain chain) throws IOException, ServletException {
        try {
            TenantContext.runAs(scope.workspaceId(), scope.projectId(), () -> {
                try {
                    chain.doFilter(request, response);
                } catch (IOException | ServletException ex) {
                    throw new CheckedChainException(ex);
                }
            });
        } catch (CheckedChainException ex) {
            // The container and the outer filters handle these by type.
            if (ex.getCause() instanceof IOException io) {
                throw io;
            }
            throw (ServletException) ex.getCause();
        }
    }

    /** Carries a checked exception of the chain through the scope, which takes a Runnable. */
    private static final class CheckedChainException extends RuntimeException {
        private CheckedChainException(Exception cause) {
            super(cause);
        }
    }
}

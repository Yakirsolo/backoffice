package com.backoffice.backend.tenancy;

import com.backoffice.backend.domain.repository.CustomerRepository;
import com.backoffice.backend.exception.NotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;
import java.util.UUID;

/**
 * Every /customers/{customerId}/... route acts on one customer's records, and several services
 * write child rows (payments, meetings, photos...) without loading the customer first. This
 * checks once, for all of them, that the customer belongs to the caller's tenant. existsById is
 * a query, so @TenantId filters it: another tenant's customer looks exactly like a missing one.
 */
@Component
@RequiredArgsConstructor
public class CustomerOwnershipInterceptor implements HandlerInterceptor {

    private final CustomerRepository customerRepository;

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull Object handler) {
        @SuppressWarnings("unchecked")
        Map<String, String> vars = (Map<String, String>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        String raw = vars == null ? null : vars.get("customerId");
        if (raw == null) {
            return true;
        }
        UUID customerId;
        try {
            customerId = UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return true; // malformed id: let the controller's own binding reject it
        }
        if (!customerRepository.existsById(customerId)) {
            throw new NotFoundException("Customer not found: " + customerId);
        }
        return true;
    }
}

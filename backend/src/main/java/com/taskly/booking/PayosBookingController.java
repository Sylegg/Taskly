package com.taskly.booking;

import com.taskly.common.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class PayosBookingController {
    private final PayosBookingService payments;

    PayosBookingController(PayosBookingService payments) { this.payments = payments; }

    public record Start(@NotNull UUID quoteId,@Min(0) long balanceAmount) {}

    @PostMapping("/users/me/bank-payments")
    @PreAuthorize("hasRole('CUSTOMER')")
    ApiResponse<Map<String,Object>> start(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Start request) {
        return ApiResponse.success(payments.start(user(jwt), request.quoteId(), request.balanceAmount()));
    }

    @GetMapping("/users/me/bank-payments/pending")
    @PreAuthorize("hasRole('CUSTOMER')")
    ApiResponse<Map<String,Object>> pending(@AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.success(payments.pending(user(jwt)));
    }

    @GetMapping("/users/me/bank-payments/{id}")
    @PreAuthorize("hasRole('CUSTOMER')")
    ApiResponse<Map<String,Object>> status(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return ApiResponse.success(payments.status(user(jwt), id));
    }

    @PostMapping("/users/me/bank-payments/{id}/cancel")
    @PreAuthorize("hasRole('CUSTOMER')")
    ApiResponse<Map<String,Object>> cancel(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return ApiResponse.success(payments.cancel(user(jwt), id));
    }

    @GetMapping("/admin/tasks/{id}/bank-payment")
    @PreAuthorize("hasAnyRole('ADMIN','SUPER_ADMIN') and hasAuthority('PAYMENT_VIEW')")
    ApiResponse<Map<String,Object>> adminStatus(@PathVariable UUID id) {
        return ApiResponse.success(payments.adminStatus(id, false));
    }

    @PostMapping("/admin/tasks/{id}/bank-payment")
    @PreAuthorize("hasAnyRole('ADMIN','SUPER_ADMIN') and hasAuthority('PAYMENT_MANAGE')")
    ApiResponse<Map<String,Object>> reconcile(@PathVariable UUID id) {
        return ApiResponse.success(payments.adminStatus(id, true));
    }

    @PostMapping("/webhooks/payos")
    Map<String,Boolean> webhook(@RequestBody Map<String,Object> event) {
        payments.webhook(event);
        return Map.of("success", true);
    }

    private UUID user(Jwt jwt) { return UUID.fromString(jwt.getSubject()); }
}

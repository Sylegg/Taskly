package com.taskly.booking;

import com.taskly.common.exception.DomainException;
import java.time.Instant;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.payos.PayOS;
import vn.payos.core.ClientOptions;
import vn.payos.exception.APIException;
import vn.payos.exception.PayOSException;
import vn.payos.model.v2.paymentRequests.CreatePaymentLinkRequest;
import vn.payos.model.v2.paymentRequests.CreatePaymentLinkResponse;
import vn.payos.model.v2.paymentRequests.PaymentLink;
import vn.payos.model.webhooks.WebhookData;

@Component
class PayosGateway {
    private final PayOS client;
    private final String callback;

    PayosGateway(@Value("${PAYOS_CLIENT_ID:}") String id, @Value("${PAYOS_API_KEY:}") String key,
            @Value("${PAYOS_CHECKSUM_KEY:}") String checksum,
            @Value("${PAYOS_RETURN_URL:https://taskly-three-rouge.vercel.app/}") String callback) {
        client = id.isBlank() || key.isBlank() || checksum.isBlank() ? null : new PayOS(ClientOptions.builder()
                .clientId(id.trim()).apiKey(key.trim()).checksumKey(checksum.trim()).timeoutMs(4000).maxRetries(0).build());
        this.callback = callback;
    }

    boolean enabled() { return client != null; }

    void requireEnabled() {
        if (!enabled()) throw unavailable();
    }

    CreatePaymentLinkResponse create(long order, long amount, Instant expires) {
        requireEnabled();
        try {
            return client.paymentRequests().create(CreatePaymentLinkRequest.builder()
                    .orderCode(order).amount(amount).description("TL" + Long.toString(order,36).toUpperCase(java.util.Locale.ROOT))
                    .returnUrl(callback).cancelUrl(callback).expiredAt(expires.getEpochSecond()).build());
        } catch (PayOSException ex) {
            throw unavailable();
        }
    }

    PaymentLink lookup(long order, String linkId) {
        requireEnabled();
        try {
            return linkId == null ? client.paymentRequests().get(order) : client.paymentRequests().get(linkId);
        } catch (APIException ex) {
            if (ex.getErrorCode().filter("101"::equals).isPresent()) return null;
            throw unavailable();
        } catch (PayOSException ex) {
            throw unavailable();
        }
    }

    PaymentLink cancel(String linkId) {
        requireEnabled();
        try {
            return client.paymentRequests().cancel(linkId, "TaskLy: huy yeu cau thanh toan");
        } catch (PayOSException ex) {
            throw unavailable();
        }
    }

    WebhookData verify(Map<String,Object> payload) {
        requireEnabled();
        try {
            return client.webhooks().verify(payload);
        } catch (PayOSException | IllegalArgumentException ex) {
            throw new DomainException("PAYOS_SIGNATURE_INVALID", "Dữ liệu webhook không hợp lệ.", HttpStatus.BAD_REQUEST);
        }
    }

    static DomainException unavailable() {
        return new DomainException("PAYMENT_PROVIDER_UNAVAILABLE", "Chưa thể kết nối payOS. Vui lòng kiểm tra lại trạng thái trước khi chuyển tiền.", HttpStatus.SERVICE_UNAVAILABLE);
    }
}

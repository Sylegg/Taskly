package com.taskly.booking;

import com.taskly.common.exception.DomainException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.payos.model.v2.paymentRequests.PaymentLink;

@Service
public class PayosBookingService {
    private static final Set<String> OPEN = Set.of("CREATING", "PENDING", "PROCESSING", "UNDERPAID");
    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final String ORDER = """
        SELECT b.*, t.customer_id,t.status AS task_status,t.scheduled_at,p.balance_amount,p.quote_id
        FROM payos_booking_payments b JOIN tasks t ON t.id=b.task_id
        JOIN task_booking_payments p ON p.task_id=t.id
        """;
    private final JdbcTemplate db;
    private final BookingCheckout checkout;
    private final PayosGateway gateway;
    private final Clock clock;
    private final TransactionTemplate tx;

    PayosBookingService(JdbcTemplate db, BookingCheckout checkout, PayosGateway gateway, Clock clock,
            PlatformTransactionManager transactions) {
        this.db = db;
        this.checkout = checkout;
        this.gateway = gateway;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    public Map<String,Object> start(UUID owner, UUID quote, long balance) {
        gateway.requireEnabled();
        UUID task = tx.execute(ignored -> {
            lockOwner(owner);
            var outstanding = db.queryForList(ORDER + """
                 WHERE t.customer_id=? AND t.status='DRAFT'
                 AND b.status IN ('CREATING','PENDING','PROCESSING','UNDERPAID') ORDER BY b.created_at LIMIT 1
                 """, owner);
            if (!outstanding.isEmpty()) return (UUID) outstanding.getFirst().get("task_id");
            var booking = checkout.prepareBank(owner, quote, balance);
            UUID id = (UUID) booking.get("id");
            if (db.queryForObject("SELECT COUNT(*) FROM payos_booking_payments WHERE task_id=?", Integer.class, id)>0) {
                return id;
            }
            if (!"DRAFT".equals(booking.get("status"))) throw error("BANK_ALREADY_POSTED", "Đơn này đã được đăng.", HttpStatus.CONFLICT);
            var source = db.queryForMap("SELECT p.amount-p.balance_amount AS due,t.scheduled_at FROM task_booking_payments p JOIN tasks t ON t.id=p.task_id WHERE p.task_id=?", id);
            Instant now = clock.instant();
            Instant expires = now.plusSeconds(900);
            Instant scheduled = instant(source.get("scheduled_at"));
            if (scheduled.isBefore(expires)) expires = scheduled;
            if (!expires.isAfter(now.plusSeconds(60))) throw error("BANK_SCHEDULE_TOO_SOON", "Chọn giờ thực hiện cách hiện tại hơn một phút để thanh toán.", HttpStatus.CONFLICT);
            long code = db.queryForObject("SELECT nextval('payos_booking_order_code')", Long.class);
            db.update("""
                INSERT INTO payos_booking_payments(task_id,order_code,status,requested_amount,expires_at,created_at)
                VALUES(?,?,'CREATING',?,?,?)
                """, id, code, amount(source,"due"), Timestamp.from(expires), Timestamp.from(now));
            return id;
        });
        return refresh(owner, Objects.requireNonNull(task), true, false);
    }

    public Map<String,Object> pending(UUID owner) {
        var rows = db.queryForList(ORDER + """
             WHERE t.customer_id=? AND t.status='DRAFT' AND b.status IN ('CREATING','PENDING','PROCESSING','UNDERPAID')
             ORDER BY b.created_at DESC LIMIT 1
             """, owner);
        return rows.isEmpty() ? Map.of() : view(rows.getFirst(), true);
    }

    public Map<String,Object> status(UUID owner, UUID task) { return refresh(owner, task, true, false); }
    public Map<String,Object> cancel(UUID owner, UUID task) { return refresh(owner, task, false, true); }

    public Map<String,Object> adminStatus(UUID task, boolean reconcile) {
        var booking = byTask(task);
        if (reconcile) refresh((UUID) booking.get("customer_id"), task, false, false);
        return view(byTask(task), false);
    }

    public void webhook(Map<String,Object> payload) {
        var event = gateway.verify(payload);
        if (!"00".equals(event.getCode()) || !"VND".equals(event.getCurrency()) || event.getAmount()==null
                || event.getAmount()<=0 || event.getOrderCode()==null || event.getReference()==null || event.getReference().isBlank()
                || event.getPaymentLinkId()==null || event.getPaymentLinkId().isBlank()) return;
        var rows = db.queryForList(ORDER + " WHERE b.order_code=?", event.getOrderCode());
        if (rows.isEmpty()) return;
        var booking = rows.getFirst();
        if (booking.get("link_id") != null && !booking.get("link_id").equals(event.getPaymentLinkId())) return;
        UUID task = (UUID) booking.get("task_id");
        tx.executeWithoutResult(ignored -> {
            lockOwner((UUID) booking.get("customer_id"));
            lockTask(task);
            var current = byTask(task);
            var link = gateway.lookup(event.getOrderCode(), event.getPaymentLinkId());
            if (link == null || !event.getPaymentLinkId().equals(link.getId()) || link.getTransactions() == null
                    || link.getTransactions().stream().noneMatch(t -> event.getReference().equals(t.getReference()) && event.getAmount().equals(t.getAmount()))) {
                return;
            }
            apply(current, link);
        });
    }

    private Map<String,Object> refresh(UUID owner, UUID task, boolean customerView, boolean cancel) {
        return tx.execute(ignored -> {
            var row = byTask(task);
            if (!owner.equals(row.get("customer_id"))) throw notFound();
            lockOwner(owner);
            lockTask(task);
            row = byTask(task);
            String status = row.get("status").toString();
            if (cancel && (!"DRAFT".equals(row.get("task_status")) || !OPEN.contains(status))) return view(row, customerView);
            Instant now = clock.instant();
            if (customerView && !cancel && !"CREATING".equals(status) && (!OPEN.contains(status)
                    || row.get("reconciled_at") != null && instant(row.get("reconciled_at")).isAfter(now.minusSeconds(4)))) {
                return view(row, true);
            }
            long code = amount(row,"order_code");
            var link = gateway.lookup(code, (String)row.get("link_id"));
            if (link == null) {
                if (!"CREATING".equals(status) || row.get("link_id") != null) throw PayosGateway.unavailable();
                if (cancel || !instant(row.get("expires_at")).isAfter(now.plusSeconds(10))) {
                    db.update("UPDATE payos_booking_payments SET status=?,reconciled_at=? WHERE task_id=?",
                        cancel?"CANCELLED":"EXPIRED", Timestamp.from(now), task);
                } else {
                    var created = gateway.create(code, amount(row,"requested_amount"), instant(row.get("expires_at")));
                    if (!Objects.equals(created.getOrderCode(),code) || !Objects.equals(created.getAmount(),amount(row,"requested_amount"))
                            || !"VND".equals(created.getCurrency()) || created.getPaymentLinkId()==null || created.getPaymentLinkId().isBlank()) {
                        throw PayosGateway.unavailable();
                    }
                    db.update("""
                         UPDATE payos_booking_payments SET link_id=?,bank_bin=?,account_number=?,account_name=?,
                           transfer_description=?,qr_payload=?,status='PENDING',reconciled_at=? WHERE task_id=?
                         """, created.getPaymentLinkId(), created.getBin(), created.getAccountNumber(), created.getAccountName(),
                         created.getDescription(), created.getQrCode(), Timestamp.from(now), task);
                }
            } else {
                validateLink(row, link);
                // A timeout can create the link remotely without returning the bank details or QR.
                // Close that unpresentable link before allowing a new quote to generate another one.
                boolean missingQr = "CREATING".equals(status) && row.get("qr_payload") == null
                        && link.getAmountPaid()==0 && link.getTransactions().isEmpty();
                if ((cancel || missingQr) && OPEN.contains(link.getStatus().name())) link = gateway.cancel(link.getId());
                apply(row, link);
            }
            return view(byTask(task), customerView);
        });
    }

    private void validateLink(Map<String,Object> row, PaymentLink link) {
        if (link.getId()==null || link.getId().isBlank() || !Objects.equals(link.getOrderCode(),amount(row,"order_code"))
                || !Objects.equals(link.getAmount(),amount(row,"requested_amount"))
                || row.get("link_id") != null && !row.get("link_id").equals(link.getId())
                || link.getStatus()==null || link.getTransactions()==null || link.getAmountPaid()==null || link.getAmountPaid()<0) {
            throw PayosGateway.unavailable();
        }
    }

    private void apply(Map<String,Object> row, PaymentLink link) {
        validateLink(row, link);
        UUID task = (UUID) row.get("task_id");
        Instant now = clock.instant();
        for (var transfer : link.getTransactions()) {
            if (transfer.getReference()==null || transfer.getReference().isBlank() || transfer.getReference().length()>200
                    || transfer.getAmount()==null || transfer.getAmount()<=0) throw PayosGateway.unavailable();
            var ts = parseTransferTime(transfer.getTransactionDateTime());
            if (ts.isBefore(instant(row.get("created_at")).minusSeconds(300))) throw PayosGateway.unavailable();
            db.update("""
                INSERT INTO payos_booking_transactions(reference,task_id,amount,transferred_at,recorded_at)
                VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING
                """, transfer.getReference(),task,transfer.getAmount(),Timestamp.from(ts),Timestamp.from(now));
            if (db.queryForObject("SELECT COUNT(*) FROM payos_booking_transactions WHERE reference=? AND task_id=? AND amount=?",
                    Integer.class,transfer.getReference(),task,transfer.getAmount()) != 1) throw PayosGateway.unavailable();
        }
        long received = db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM payos_booking_transactions WHERE task_id=?",Long.class,task);
        long expected = amount(row,"requested_amount");
        if (received < link.getAmountPaid() || received < amount(row,"received_amount")) throw PayosGateway.unavailable();
        String status = link.getStatus().name();
        boolean previouslyPosted = !"DRAFT".equals(row.get("task_status"));
        boolean previouslyClosed = !OPEN.contains(row.get("status").toString());
        if (previouslyClosed || previouslyPosted) status = row.get("status").toString();
        if (!previouslyClosed && !previouslyPosted && "PAID".equals(status)) {
            if (received<expected || link.getAmountPaid()<expected) throw PayosGateway.unavailable();
            if (instant(row.get("scheduled_at")).isAfter(now)) {
                checkout.postPaidBank(task,(UUID)row.get("customer_id"));
                previouslyPosted=true;
            } else {
                status="EXPIRED";
            }
        } else if (OPEN.contains(status) && received>0) {
            status="UNDERPAID";
        }
        long credit = previouslyPosted ? Math.max(0,received-expected) : OPEN.contains(status) ? 0 : received;
        db.update("""
            UPDATE payos_booking_payments SET status=?,link_id=?,received_amount=?,wallet_credit=?,reconciled_at=?
            WHERE task_id=?
            """,status,link.getId(),received,credit,Timestamp.from(now),task);
    }

    @Scheduled(fixedDelay=30000)
    public void reconcileOutstanding() {
        if (!gateway.enabled()) return;
        var rows = db.queryForList(ORDER + """
            WHERE (b.status IN ('CREATING','PENDING','PROCESSING','UNDERPAID')
                OR (b.link_id IS NOT NULL AND b.created_at>?))
              AND (b.reconciled_at IS NULL OR b.reconciled_at<?)
              AND (b.last_attempt_at IS NULL OR b.last_attempt_at<?)
            ORDER BY COALESCE(b.last_attempt_at,b.reconciled_at,b.created_at) LIMIT 8
            """,Timestamp.from(clock.instant().minusSeconds(172800)),Timestamp.from(clock.instant().minusSeconds(25)),
                Timestamp.from(clock.instant().minusSeconds(25)));
        for (var row : rows) {
            try {
                refresh((UUID)row.get("customer_id"),(UUID)row.get("task_id"),false,false);
            } catch (DomainException unavailable) {
                // Keep the last verified state. A failed call alone never changes the booking or wallet.
                db.update("UPDATE payos_booking_payments SET last_attempt_at=? WHERE task_id=?",
                        Timestamp.from(clock.instant()),row.get("task_id"));
            }
        }
    }

    private void lockOwner(UUID owner) { db.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE",UUID.class,owner); }
    private void lockTask(UUID task) { db.queryForObject("SELECT id FROM tasks WHERE id=? FOR UPDATE",UUID.class,task); }
    private Map<String,Object> byTask(UUID task) {
        return db.queryForList(ORDER+" WHERE b.task_id=?",task).stream().findFirst().orElseThrow(PayosBookingService::notFound);
    }

    private Map<String,Object> view(Map<String,Object> row, boolean customerView) {
        var result = new LinkedHashMap<String,Object>();
        for (String key : new String[]{"task_id","quote_id","order_code","status","task_status","requested_amount","received_amount","balance_amount","wallet_credit","expires_at","reconciled_at"}) {
            result.put(key, row.get(key));
        }
        long remaining=Math.max(0,amount(row,"requested_amount")-amount(row,"received_amount"));
        result.put("remaining_amount",remaining);
        result.put("transactions",transactions(db,(UUID)row.get("task_id")));
        if (customerView && OPEN.contains(row.get("status").toString()) && remaining>0
                && instant(row.get("expires_at")).isAfter(clock.instant())) {
            for (String key : new String[]{"bank_bin","account_number","account_name","transfer_description"}) result.put(key,row.get(key));
            if (row.get("bank_bin") instanceof String bin) {
                var banks = java.util.ResourceBundle.getBundle("vietqr-banks",java.util.Locale.ROOT);
                result.put("bank_name",banks.containsKey(bin) ? banks.getString(bin) : bin);
            }
            if (row.get("qr_payload") instanceof String qr && !qr.isBlank()) {
                result.put("qr_image",VietQrImage.png(qr,remaining,amount(row,"requested_amount")));
            }
        }
        return result;
    }

    static java.util.List<Map<String,Object>> transactions(JdbcTemplate db,UUID task) {
        return db.queryForList("SELECT reference,amount,transferred_at FROM payos_booking_transactions WHERE task_id=? ORDER BY transferred_at,reference",task);
    }
    private static long amount(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
    private static Instant instant(Object value) {
        if (value instanceof Timestamp ts) return ts.toInstant();
        if (value instanceof java.time.OffsetDateTime date) return date.toInstant();
        if (value instanceof Instant date) return date;
        throw PayosGateway.unavailable();
    }
    private static Instant parseTransferTime(String date) {
        if (date==null) throw PayosGateway.unavailable();
        String iso = date.replace(' ','T');
        try { return java.time.OffsetDateTime.parse(iso).toInstant(); }
        catch (java.time.format.DateTimeParseException noOffset) {
            try { return LocalDateTime.parse(iso).atZone(VIETNAM).toInstant(); }
            catch (java.time.format.DateTimeParseException malformed) { throw PayosGateway.unavailable(); }
        }
    }
    private static DomainException notFound() { return error("BANK_PAYMENT_NOT_FOUND","Không tìm thấy yêu cầu thanh toán.",HttpStatus.NOT_FOUND); }
    private static DomainException error(String code,String message,HttpStatus status) { return new DomainException(code,message,status); }
}

package com.taskly.booking;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

final class CustomerBalance {
 private CustomerBalance() {}
 static long available(JdbcTemplate db, UUID owner) {
  long credits=db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM customer_refund_credits WHERE customer_id=?",Long.class,owner);
  long reserved=db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM customer_refund_withdrawals WHERE customer_id=? AND status IN ('PENDING','PAID')",Long.class,owner);
  long spent=db.queryForObject("""
      SELECT COALESCE(SUM(p.balance_amount),0) FROM task_booking_payments p JOIN tasks t ON t.id=p.task_id
      LEFT JOIN payos_booking_payments b ON b.task_id=t.id WHERE t.customer_id=?
      AND (b.task_id IS NULL OR t.status<>'DRAFT' OR b.status IN ('CREATING','PENDING','PROCESSING','UNDERPAID'))
      """,Long.class,owner);
  long deposits=db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM partner_wallet_transactions WHERE user_id=? AND user_role='CUSTOMER' AND type='DEPOSIT' AND status='COMPLETED'",Long.class,owner);
  long bankCredits=db.queryForObject("SELECT COALESCE(SUM(b.wallet_credit),0) FROM payos_booking_payments b JOIN tasks t ON t.id=b.task_id WHERE t.customer_id=?",Long.class,owner);
  return credits+deposits+bankCredits-reserved-spent;
 }
}

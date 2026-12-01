CREATE SEQUENCE payos_booking_order_code START WITH 1000000000;

CREATE TABLE payos_booking_payments (
    task_id UUID PRIMARY KEY REFERENCES task_booking_payments(task_id),
    order_code BIGINT NOT NULL UNIQUE,
    link_id VARCHAR(100) UNIQUE,
    status VARCHAR(24) NOT NULL,
    requested_amount BIGINT NOT NULL CHECK (requested_amount > 0),
    received_amount BIGINT NOT NULL DEFAULT 0 CHECK (received_amount >= 0),
    wallet_credit BIGINT NOT NULL DEFAULT 0 CHECK (wallet_credit >= 0),
    bank_bin VARCHAR(20),
    account_number VARCHAR(50),
    account_name VARCHAR(255),
    transfer_description VARCHAR(100),
    qr_payload TEXT,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    reconciled_at TIMESTAMP WITH TIME ZONE,
    last_attempt_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE payos_booking_transactions (
    reference VARCHAR(200) PRIMARY KEY,
    task_id UUID NOT NULL REFERENCES payos_booking_payments(task_id),
    amount BIGINT NOT NULL CHECK (amount > 0),
    transferred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX payos_transactions_by_task ON payos_booking_transactions(task_id, transferred_at);
CREATE INDEX payos_status_reconciliation ON payos_booking_payments(status, last_attempt_at, reconciled_at);

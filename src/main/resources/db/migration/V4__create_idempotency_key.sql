-- Idempotency keys for POST /transfers.
--
-- A key is inserted in the same database transaction as the transfer it
-- produced, so a key exists if and only if its transfer committed. The
-- foreign key is deferred because the key row is written first: that write
-- is what serializes concurrent requests that carry the same key.
create table idempotency_key (
    key         text        primary key check (length(key) between 1 and 255),
    fingerprint bytea       not null check (length(fingerprint) = 32),  -- SHA-256 of the canonical request
    transfer_id uuid        not null unique
        references transfer (id) deferrable initially deferred,
    created_at  timestamptz not null default now()
);

create trigger idempotency_key_no_update_delete
    before update or delete on idempotency_key
    for each row execute function reject_journal_mutation();
create trigger idempotency_key_no_truncate
    before truncate on idempotency_key
    for each statement execute function reject_journal_mutation();

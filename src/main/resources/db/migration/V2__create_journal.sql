-- Transfers (journal transaction headers) and journal lines.
--
-- Amounts are bigint minor units. A line's amount is signed: positive is a
-- debit, negative is a credit. Long.MIN_VALUE is excluded so that negating any
-- stored amount (which is what a reversal does) cannot overflow.
create table transfer (
    id          uuid        primary key,
    currency    text        not null check (currency ~ '^[A-Z]{3}$'),
    description text        check (length(description) <= 500),
    reverses_id uuid        unique,
    posted_at   timestamptz not null default now(),

    constraint transfer_id_currency_uk unique (id, currency),
    constraint transfer_not_self_reversal check (reverses_id <> id),
    -- A reversal must be in the same currency as the transfer it reverses.
    constraint transfer_reverses_fk foreign key (reverses_id, currency)
        references transfer (id, currency)
);

create table journal_line (
    id          bigint generated always as identity primary key,
    transfer_id uuid   not null,
    account_id  uuid   not null,
    currency    text   not null,
    amount      bigint not null check (amount <> 0 and amount <> -9223372036854775808),

    -- Both composite keys carry the currency, so a line can only exist if its
    -- transfer and its account are in the same currency. No mixed-currency
    -- transfer can be stored, whoever writes it.
    constraint journal_line_transfer_fk foreign key (transfer_id, currency)
        references transfer (id, currency),
    constraint journal_line_account_fk foreign key (account_id, currency)
        references account (id, currency),
    constraint journal_line_one_per_account unique (transfer_id, account_id)
);

-- Serves GET /accounts/{id}/entries (keyset pagination on id).
create index journal_line_account_idx on journal_line (account_id, id);

-- Double-entry rule: every transfer has at least two lines and its lines sum
-- to exactly zero. Lines are inserted one statement at a time, so the check
-- cannot run per statement; it is a constraint trigger deferred to commit.
-- SET CONSTRAINTS ... IMMEDIATE only makes the check run earlier; there is no
-- way for a session to skip it.
create function check_transfer_balanced() returns trigger
    language plpgsql as
$$
declare
    tid        uuid;
    line_count bigint;
    total      numeric;  -- sum(bigint) is numeric in PostgreSQL: cannot overflow
begin
    if tg_table_name = 'transfer' then
        tid := new.id;
    else
        tid := new.transfer_id;
    end if;

    select count(*), coalesce(sum(amount), 0)
      into line_count, total
      from journal_line
     where transfer_id = tid;

    if line_count < 2 then
        raise exception using
            errcode = 'check_violation',
            message = format('transfer %s has %s journal line(s); at least 2 are required', tid, line_count);
    end if;
    if total <> 0 then
        raise exception using
            errcode = 'check_violation',
            message = format('transfer %s is unbalanced: its lines sum to %s', tid, total);
    end if;
    return null;
end
$$;

create constraint trigger transfer_balanced_on_line
    after insert on journal_line
    deferrable initially deferred
    for each row execute function check_transfer_balanced();

-- Catches a transfer header committed with no lines at all.
create constraint trigger transfer_balanced_on_header
    after insert on transfer
    deferrable initially deferred
    for each row execute function check_transfer_balanced();

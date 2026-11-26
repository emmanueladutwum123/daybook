-- Accounts and their materialized balances.
--
-- balance is the signed sum of every journal line posted to the account:
-- debits are positive, credits are negative. Whether a positive number is
-- "normal" depends on the account type (assets and expenses are debit-normal;
-- liabilities, equity and revenue are credit-normal). The API presents the
-- normal-side figure; the database stores one convention for every type so
-- that the sum over all accounts in a currency is always exactly zero.
-- Long.MIN_VALUE is excluded so the normal-side figure (a negation for
-- credit-normal accounts) always fits in a bigint.
create table account (
    id         uuid        primary key,
    name       text        check (length(name) <= 200),
    currency   text        not null check (currency ~ '^[A-Z]{3}$'),
    type       text        not null check (type in ('ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE')),
    balance    bigint      not null default 0 check (balance <> -9223372036854775808),
    created_at timestamptz not null default now(),

    -- Target for the composite foreign key from journal_line, which pins
    -- every line's currency to its account's currency.
    constraint account_id_currency_uk unique (id, currency)
);

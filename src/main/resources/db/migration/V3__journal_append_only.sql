-- The journal is append-only. Corrections are reversing entries.
--
-- Two layers enforce this. The application role is granted only SELECT and
-- INSERT on these tables (V5). These triggers also stop the owning role,
-- which holds every privilege. A superuser or the table owner can still
-- disable a trigger with ALTER TABLE; the README records that limit.
create function reject_journal_mutation() returns trigger
    language plpgsql as
$$
begin
    raise exception using
        errcode = 'restrict_violation',
        message = format('%s is append-only: %s is not allowed', tg_table_name, tg_op);
end
$$;

create trigger transfer_no_update_delete
    before update or delete on transfer
    for each row execute function reject_journal_mutation();
create trigger transfer_no_truncate
    before truncate on transfer
    for each statement execute function reject_journal_mutation();

create trigger journal_line_no_update_delete
    before update or delete on journal_line
    for each row execute function reject_journal_mutation();
create trigger journal_line_no_truncate
    before truncate on journal_line
    for each statement execute function reject_journal_mutation();

-- Privileges for the role the service connects as.
--
-- Migrations run as the schema owner. The service runs as daybook_app, which
-- can read everything but can only INSERT into the journal tables, and can
-- UPDATE exactly one column anywhere: account.balance. Login and password for
-- daybook_app are provisioned outside migrations (docker/initdb for local
-- runs and tests); the role is created here without login if it is missing so
-- that the grants below always apply.
do
$$
begin
    if not exists (select 1 from pg_roles where rolname = 'daybook_app') then
        create role daybook_app nologin;
    end if;
end
$$;

grant usage on schema public to daybook_app;

grant select, insert on account to daybook_app;
grant update (balance) on account to daybook_app;

grant select, insert on transfer, journal_line, idempotency_key to daybook_app;
grant usage on sequence journal_line_id_seq to daybook_app;

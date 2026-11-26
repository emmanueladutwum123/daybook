-- Local development and test only: the login role the service connects as.
-- Privileges are granted by the Flyway migration V5__grant_app_role.sql.
create role daybook_app login password 'daybook_app';

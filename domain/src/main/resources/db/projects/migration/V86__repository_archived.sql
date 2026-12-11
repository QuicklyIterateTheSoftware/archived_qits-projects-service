-- Real catalog-level repository archiving (epic qits-3743): archived state lives on the
-- repository row itself rather than in .config/qits/repository.yml, and archiving renames the
-- repository to archived_<name> while keeping its opaque storage id.
--
-- repository_name.name is already varchar(255) not null (V1__init.sql), which comfortably fits
-- archived_<64-char-name> (73 characters) with no column widening needed.

alter table Repository add column archived boolean not null default false;
alter table Repository add column archived_at timestamp(6) with time zone;

# PostgreSQL Flyway Database Migrations (i.e. Upgrades)

The SQL scripts in this directory are PostgreSQL-specific database migrations. They are
used to automatically upgrade your DSpace database using [Flyway](http://flywaydb.org/).
As such, these scripts are automatically called by Flyway when the DSpace
`DatabaseUtils` initializes.

During that process, Flyway determines which version of DSpace your database is using
and then executes the appropriate upgrade script(s) to bring it up to the latest 
version. 

If any failures occur, Flyway will "rollback" the upgrade script which resulted
in an error and log the issue in the DSpace log file at `[dspace]/log/dspace.log.[date]`

**WARNING:** IT IS NOT RECOMMENDED TO RUN THESE SCRIPTS MANUALLY. If you do so,
Flyway will may throw failures the next time you startup DSpace, as Flyway will
not realize you manually ran one or more scripts.

Please see the Flyway Documentation for more information: http://flywaydb.org/

## Rules for our migrations

These rules hold for this directory and for `../h2`. The `Released migrations` check in CI fails a PR that breaks
the first one.

* Never rename, change or delete a released migration, not even its comments. Flyway stores the version, the name and
  the checksum of every migration it ran. If they differ from the file, `database migrate` fails on an existing
  database and no later migration runs. To correct a released migration, add a new one.
* A migration ported from 7.6 keeps its name and content, e.g. `V7.6_2026.11.12__Handle_upper_unique_index.sql`.
  A database upgraded from 7.6 already ran it under that name.
* A migration that only exists on v9 is named `V9.3_<date>__<description>.sql`, with the date as `yyyy.MM.dd`.
* CLARIN-DSpace 7.6 has four migrations of DSpace under other versions. The files here keep the versions of DSpace.
  `ClarinMigrationVersionCallback` renames the other versions in the table `schema_version` before Flyway checks it.

A ported 7.6 migration has a lower version than the v9 ones, so plain `dspace database migrate` skips it on a v9
database. Always run `dspace database migrate ignored`.

## Using the update-sequences.sql script

The `update-sequences.sql` script in this directory may still be used to update
your internal database counts if you feel they have gotten out of "sync". This
may sometimes occur after large restores of content (e.g. when using the DSpace
[AIP Backup and Restore](https://wiki.lyrasis.org/display/DSDOC9x/AIP+Backup+and+Restore)
feature).

This `update-sequences.sql` script can be executed by running 
"dspace database update-sequences". It will not harm your 
database (or its contents) in any way. It just ensures all database counts (i.e.
sequences) are properly set to the next available value.


/*
 * One-time local setup for the RCC Legends jersey draw.
 *
 * Creates two databases: one for development, and one the integration tests wipe and re-migrate on
 * every run. Nothing else on the server is touched.
 *
 *   sqlcmd -S localhost -U sa -P <password> -i backend/db/setup-local.sql
 *
 * Credentials are never stored in this repository. The application reads them from the environment
 * (RCC_DB_URL / RCC_DB_USER / RCC_DB_PASSWORD) or from the gitignored
 * src/main/resources/application-local.properties. See backend/README.md.
 *
 * Note on privileges: connecting the application as `sa` is acceptable on a local development
 * machine but should not be carried into production — there, give the application its own login with
 * rights only on its own database. The application never needs to create schema in any case: Flyway
 * owns the schema and Hibernate runs with ddl-auto=validate, so a mismatch between the entities and
 * the migrations fails at startup rather than silently altering a table.
 */

SET NOCOUNT ON;
GO

IF DB_ID('RccLegendsDraw') IS NULL
BEGIN
    CREATE DATABASE RccLegendsDraw;
    PRINT 'Created database RccLegendsDraw';
END
ELSE
    PRINT 'Database RccLegendsDraw already exists';
GO

IF DB_ID('RccLegendsDrawTest') IS NULL
BEGIN
    CREATE DATABASE RccLegendsDrawTest;
    PRINT 'Created database RccLegendsDrawTest';
END
ELSE
    PRINT 'Database RccLegendsDrawTest already exists';
GO

SELECT name, state_desc, collation_name
FROM sys.databases
WHERE name IN ('RccLegendsDraw', 'RccLegendsDrawTest');
GO

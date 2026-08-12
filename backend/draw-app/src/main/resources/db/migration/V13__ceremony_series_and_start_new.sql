/*
 * Allow a fresh Senior/Junior pair after the previous ceremony completes.
 *
 * Previously UNIQUE(event_id, category) blocked Start New forever once RCC-2026-001-S/J existed.
 * Completed and cancelled rounds are history; only one open (non-terminal) round per category may exist.
 *
 * ceremony_series groups a Senior+Junior pair created together so overview and lock-order always look
 * at the same generation.
 *
 * SQL Server filtered indexes cannot use NOT IN — use <> comparisons instead.
 */

IF COL_LENGTH('draws', 'ceremony_series') IS NULL
BEGIN
    ALTER TABLE draws ADD ceremony_series INT NULL;
END
GO

UPDATE draws
SET ceremony_series = 1
WHERE category IS NOT NULL
  AND ceremony_series IS NULL;
GO

IF EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'uq_draws_event_category' AND object_id = OBJECT_ID('draws'))
BEGIN
    DROP INDEX uq_draws_event_category ON draws;
END
GO

IF EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'uq_draws_event_category_open' AND object_id = OBJECT_ID('draws'))
BEGIN
    DROP INDEX uq_draws_event_category_open ON draws;
END
GO

CREATE UNIQUE INDEX uq_draws_event_category_open
    ON draws (event_id, category)
    WHERE category IS NOT NULL
      AND status <> 'COMPLETED'
      AND status <> 'CANCELLED';
GO

IF EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'uq_draws_event_category_series' AND object_id = OBJECT_ID('draws'))
BEGIN
    DROP INDEX uq_draws_event_category_series ON draws;
END
GO

CREATE UNIQUE INDEX uq_draws_event_category_series
    ON draws (event_id, category, ceremony_series)
    WHERE category IS NOT NULL
      AND ceremony_series IS NOT NULL;
GO

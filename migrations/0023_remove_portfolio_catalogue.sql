-- The instrument catalogue now belongs exclusively to ETI_MARKET_DB.
-- Remove the legacy duplicate tables from the authoritative portfolio database.
DROP TABLE IF EXISTS eti_bitget_catalogue_events;
DROP TABLE IF EXISTS eti_bitget_catalogue_meta;
DROP TABLE IF EXISTS eti_bitget_catalogue;

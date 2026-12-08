--
-- Pre-release data check: find stored file names and URLs that contain ';' or its URL encoding '%3B'.
--
-- The server replaces ';' with '_' in every uploaded file name, because ';' is the path-parameter
-- separator in URL routing. The path-parameter filter refuses each request URI to this server that
-- contains ';' or '%3B' (HTTP 400). A server-local file whose stored name holds either one is thus
-- unreachable. External URLs (another host) are not affected.
--
-- Run this query against every deployed HMDM database before the release. It only reads.
-- Then follow path-parameter-url-check.md (beside this file) for each row: it tells which rows to
-- leave alone, and how to rename the stored value and the file on disk together.
--
-- Columns:
--   table_name, column_name  where the value is stored
--   id                       the row id in table_name
--   customer_id              the customer; customers.filesDir is that customer's folder in files.directory
--   value                    the stored value that matched
--   url_host                 the host of the value if it is an absolute URL, or NULL if it is a relative path.
--                            A row is server-local if url_host is NULL or is the host of this server's base.url.
--                            Every other row is an external URL: take no action.
--
-- Columns examined and not included: configurationFiles.devicePath (a path on the device, not served),
-- configurations.defaultFilePath (a device-side default), configurations.newServerUrl (a server URL, not a
-- file), customers.filesDir (set by an administrator, not uploaded), applicationVersions.apkHash,
-- applications.iconText, applicationVersionsTemp and applicationFilesToCopyTemp (scratch tables of an old
-- migration; no code reads them). applications.url was dropped by Liquibase and does not exist.

WITH matches AS (
    SELECT 'applicationVersions'::text AS table_name, 'url'::text AS column_name,
           v.id, a.customerId AS customer_id, v.url AS value
    FROM applicationVersions v
    JOIN applications a ON a.id = v.applicationId
    WHERE v.url LIKE '%;%' OR v.url ILIKE '%\%3B%' ESCAPE '\'

    UNION ALL
    SELECT 'applicationVersions', 'urlArmeabi',
           v.id, a.customerId, v.urlArmeabi
    FROM applicationVersions v
    JOIN applications a ON a.id = v.applicationId
    WHERE v.urlArmeabi LIKE '%;%' OR v.urlArmeabi ILIKE '%\%3B%' ESCAPE '\'

    UNION ALL
    SELECT 'applicationVersions', 'urlArm64',
           v.id, a.customerId, v.urlArm64
    FROM applicationVersions v
    JOIN applications a ON a.id = v.applicationId
    WHERE v.urlArm64 LIKE '%;%' OR v.urlArm64 ILIKE '%\%3B%' ESCAPE '\'

    UNION ALL
    SELECT 'uploadedFiles', 'filePath',
           f.id, f.customerId, f.filePath
    FROM uploadedFiles f
    WHERE f.filePath LIKE '%;%' OR f.filePath ILIKE '%\%3B%' ESCAPE '\'

    UNION ALL
    SELECT 'configurationFiles', 'filePath',
           cf.id, c.customerId, cf.filePath
    FROM configurationFiles cf
    JOIN configurations c ON c.id = cf.configurationId
    WHERE cf.filePath LIKE '%;%' OR cf.filePath ILIKE '%\%3B%' ESCAPE '\'

    UNION ALL
    SELECT 'configurationFiles', 'externalUrl',
           cf.id, c.customerId, cf.externalUrl
    FROM configurationFiles cf
    JOIN configurations c ON c.id = cf.configurationId
    WHERE cf.externalUrl LIKE '%;%' OR cf.externalUrl ILIKE '%\%3B%' ESCAPE '\'

    UNION ALL
    SELECT 'configurations', 'backgroundImageUrl',
           c.id, c.customerId, c.backgroundImageUrl
    FROM configurations c
    WHERE c.backgroundImageUrl LIKE '%;%' OR c.backgroundImageUrl ILIKE '%\%3B%' ESCAPE '\'

    UNION ALL
    SELECT 'settings', 'backgroundImageUrl',
           s.id, s.customerId, s.backgroundImageUrl
    FROM settings s
    WHERE s.backgroundImageUrl LIKE '%;%' OR s.backgroundImageUrl ILIKE '%\%3B%' ESCAPE '\'
)
SELECT table_name,
       column_name,
       id,
       customer_id,
       value,
       substring(value FROM '^[A-Za-z][A-Za-z0-9+.-]*://(?:[^/?#@]*@)?([^/?#:]+)') AS url_host
FROM matches
ORDER BY table_name, column_name, id;

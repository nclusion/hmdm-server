--
-- Pre-release data check: find stored file names and URLs that contain a semicolon.
--
-- Why: the server now replaces ';' with '_' in every uploaded file name (the semicolon is a
-- path-parameter separator in URL routing, so a name containing it can no longer be created).
-- Rows that were stored with ';' or its URL encoding '%3B' BEFORE this change are unreachable:
-- request URIs containing a semicolon are rejected by the path-parameter filter (HTTP 400).
-- Run these read-only queries against every deployed HMDM database before the release and
-- rename each reported row: change the stored value and move the physical file the same way
-- (replace each ';' with '_'), so that the stored value matches the file on disk.
--
-- The queries only read; they change nothing.

-- 1. Applications: the stored download URL (applications.url).
SELECT 'applications'::text AS table_name,
       a.id,
       a.customerId,
       a.url AS value
FROM applications a
WHERE a.url ILIKE '%;%'
   OR a.url ILIKE '%\%3B%' ESCAPE '\';

-- 2. Application versions: the stored download URLs (applicationVersions.url / urlArmeabi / urlArm64).
SELECT 'applicationVersions'::text AS table_name,
       v.id,
       a.customerId,
       v.url AS value
FROM applicationVersions v
JOIN applications a ON a.id = v.applicationId
WHERE v.url ILIKE '%;%'
   OR v.url ILIKE '%\%3B%' ESCAPE '\'
   OR v.urlArmeabi ILIKE '%;%'
   OR v.urlArmeabi ILIKE '%\%3B%' ESCAPE '\'
   OR v.urlArm64 ILIKE '%;%'
   OR v.urlArm64 ILIKE '%\%3B%' ESCAPE '\';

-- 3. Uploaded files: the stored file path (uploadedFiles.filePath).
--    This table has no url/checksum columns; only the file path is persisted.
SELECT 'uploadedFiles'::text AS table_name,
       f.id,
       f.customerId,
       f.filePath AS value
FROM uploadedFiles f
WHERE f.filePath ILIKE '%;%'
   OR f.filePath ILIKE '%\%3B%' ESCAPE '\';

-- 4. Configuration files: the stored file path and external URL
--    (configurationFiles.filePath / externalUrl; devicePath is a device-side location, not served).
SELECT 'configurationFiles'::text AS table_name,
       cf.id,
       c.customerId,
       cf.filePath || ' / ' || COALESCE(cf.externalUrl, '') AS value
FROM configurationFiles cf
JOIN configurations c ON c.id = cf.configurationId
WHERE cf.filePath ILIKE '%;%'
   OR cf.filePath ILIKE '%\%3B%' ESCAPE '\'
   OR cf.externalUrl ILIKE '%;%'
   OR cf.externalUrl ILIKE '%\%3B%' ESCAPE '\';

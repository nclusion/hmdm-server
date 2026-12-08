--
-- Pre-deploy data check for the v5.37 file migration. It only reads.
--
-- Upstream v5.36.1 moved file data from configurationFiles to uploadedFiles. At the first start of a
-- release with this change, FileMigrateTask (server/src/main/java/com/hmdm/task/FileMigrateTask.java)
-- reads each old-style row (configurationFiles.devicePath IS NOT NULL). It moves the row, or it DELETES it.
-- The change is one-way. Run this query against the database before the deploy, and follow
-- v5.37-file-migration.md (beside this file) for each row.
--
-- The query copies the order of the checks in FileMigrateTask. Columns:
--   id, configuration_id, customer_id, file_id, remove   the configurationFiles row
--   multi_tenant      true if a customer with id > 1 exists. The task then reads files from
--                     <files.directory>/<customers.filesDir>; else from <files.directory>.
--   disk_path         the file the task reads, relative to files.directory (only for uploaded files)
--   predicted_action  one of:
--     delete: configuration missing       the task deletes the row
--     delete: customer missing            the task deletes the row
--     delete: uploaded file row missing   the task deletes the row
--     stop: filePath missing (task aborts)            the task throws; it does not migrate the rows after it
--     stop: customer filesDir missing (task aborts)   the task throws; it does not migrate the rows after it
--     skip: path leaves files directory   the fork guard leaves the row old-style; devices no longer get it
--     move                                an external file, or a file to remove on the device: the task moves it
--     check file on disk                  the task moves the row if disk_path is a regular file, else DELETES it
--
-- The 'skip' test here is lexical (a '..' segment). The task also follows symbolic links, so a link that
-- points out of files.directory is skipped too, while this query predicts 'check file on disk'.

WITH tenancy AS (
    SELECT EXISTS (SELECT 1 FROM customers WHERE id > 1) AS multi_tenant
),
rows AS (
    SELECT cf.id,
           cf.configurationId AS configuration_id,
           cu.id AS customer_id,
           cf.fileId AS file_id,
           cf.remove,
           t.multi_tenant,
           c.id IS NOT NULL AS has_configuration,
           cu.id IS NOT NULL AS has_customer,
           uf.id IS NOT NULL AS has_uploaded_file,
           cf.filePath AS file_path,
           cu.filesDir AS files_dir
    FROM configurationFiles cf
    CROSS JOIN tenancy t
    LEFT JOIN configurations c ON c.id = cf.configurationId
    LEFT JOIN customers cu ON cu.id = c.customerId
    LEFT JOIN uploadedFiles uf ON uf.id = cf.fileId
    WHERE cf.devicePath IS NOT NULL
),
predicted AS (
    SELECT r.*,
           CASE
               WHEN r.file_id IS NULL OR r.file_path IS NULL THEN NULL
               WHEN r.multi_tenant AND COALESCE(r.files_dir, '') <> '' THEN r.files_dir || '/' || r.file_path
               ELSE r.file_path
           END AS disk_path,
           CASE
               WHEN NOT r.has_configuration THEN 'delete: configuration missing'
               WHEN NOT r.has_customer THEN 'delete: customer missing'
               WHEN r.file_id IS NULL THEN 'move'
               WHEN NOT r.has_uploaded_file THEN 'delete: uploaded file row missing'
               WHEN r.multi_tenant AND r.files_dir IS NULL THEN 'stop: customer filesDir missing (task aborts)'
               WHEN r.file_path IS NULL THEN 'stop: filePath missing (task aborts)'
               WHEN r.file_path ~ '(^|/)\.\.(/|$)'
                    OR (r.multi_tenant AND r.files_dir ~ '(^|/)\.\.(/|$)') THEN 'skip: path leaves files directory'
               WHEN r.remove THEN 'move'
               ELSE 'check file on disk'
           END AS predicted_action
    FROM rows r
)
SELECT id, configuration_id, customer_id, file_id, remove, multi_tenant, disk_path, predicted_action
FROM predicted
ORDER BY predicted_action, id;

-- Summary: the number of rows for each predicted action.
WITH tenancy AS (
    SELECT EXISTS (SELECT 1 FROM customers WHERE id > 1) AS multi_tenant
)
SELECT predicted_action, count(*) AS rows
FROM (
    SELECT CASE
               WHEN c.id IS NULL THEN 'delete: configuration missing'
               WHEN cu.id IS NULL THEN 'delete: customer missing'
               WHEN cf.fileId IS NULL THEN 'move'
               WHEN uf.id IS NULL THEN 'delete: uploaded file row missing'
               WHEN t.multi_tenant AND cu.filesDir IS NULL THEN 'stop: customer filesDir missing (task aborts)'
               WHEN cf.filePath IS NULL THEN 'stop: filePath missing (task aborts)'
               WHEN cf.filePath ~ '(^|/)\.\.(/|$)'
                    OR (t.multi_tenant AND cu.filesDir ~ '(^|/)\.\.(/|$)') THEN 'skip: path leaves files directory'
               WHEN cf.remove THEN 'move'
               ELSE 'check file on disk'
           END AS predicted_action
    FROM configurationFiles cf
    CROSS JOIN tenancy t
    LEFT JOIN configurations c ON c.id = cf.configurationId
    LEFT JOIN customers cu ON cu.id = c.customerId
    LEFT JOIN uploadedFiles uf ON uf.id = cf.fileId
    WHERE cf.devicePath IS NOT NULL
) p
GROUP BY predicted_action
ORDER BY predicted_action;

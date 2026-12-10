--
-- Pre-deploy data check for the v5.37 file migration. It only reads.
--
-- Upstream v5.36.1 moved file data from configurationFiles to uploadedFiles. At the first start of a
-- release with this change, FileMigrateTask (server/src/main/java/com/hmdm/task/FileMigrateTask.java)
-- reads each old-style row (configurationFiles.devicePath IS NOT NULL). It moves the row, or it DELETES it.
-- The change is one-way. Run this file against the database before the deploy, and follow
-- v5.37-file-migration.md (beside this file) for each row.
--
-- The file has two statements with the same prediction. The first lists the rows; the second counts them
-- for each predicted action. The prediction copies the order of the checks in FileMigrateTask.
--
-- Columns of the first statement:
--   id, configuration_id, customer_id, file_id, remove   the configurationFiles row
--   multi_tenant      true if a customer with id > 1 exists. The task then reads files from
--                     <files.directory>/<customers.filesDir>; else from <files.directory>.
--   disk_path         the file the task reads, relative to files.directory (only for uploaded files)
--   predicted_action  one of:
--     delete: configuration missing            the task deletes the row
--     delete: customer missing                 the task deletes the row
--     delete: uploaded file row missing        the task deletes the row
--     delete: path is the customer directory   filePath names no file (empty, '.' or '/'); the task deletes the row
--     stop: customer filesDir missing (task aborts)   the task throws; it migrates no row after this one
--     stop: filePath missing (task aborts)            the task throws; it migrates no row after this one
--     skip: path leaves files directory   the fork guard leaves the row old-style; devices no longer get it
--     move                                an external file, or a file to remove on the device: the task moves it
--     check file on disk                  the task moves the row if disk_path is a regular file, else DELETES it
--     check by hand: path has a .. segment   the task can skip, move or DELETE the row: the operating system
--                                         resolves each '..' only if the directory before it exists, so the
--                                         result depends on the disk; disk_path is the path as built
--
-- The query follows no symbolic link. The task does: it also skips a path that a link takes out of
-- files.directory, and it reads the file the link points to.

WITH RECURSIVE tenancy AS (
    SELECT EXISTS (SELECT 1 FROM customers WHERE id > 1) AS multi_tenant
),
old_rows AS (
    SELECT cf.id, cf.configurationId AS configuration_id, c.id AS found_configuration, cu.id AS customer_id,
           cf.fileId AS file_id, uf.id AS found_file, cf.remove, cf.filePath AS file_path,
           cu.filesDir AS files_dir, t.multi_tenant
    FROM configurationFiles cf
    CROSS JOIN tenancy t
    LEFT JOIN configurations c ON c.id = cf.configurationId
    LEFT JOIN customers cu ON cu.id = c.customerId
    LEFT JOIN uploadedFiles uf ON uf.id = cf.fileId
    WHERE cf.devicePath IS NOT NULL
),
-- The task reads <files.directory>/<customer directory>/<filePath>; the customer directory is filesDir in
-- multi-tenant mode, else empty. Normalize the customer directory and the whole path as
-- java.nio.file.Path.normalize() does: drop empty and '.' segments, and let '..' remove the segment before it.
path_parts AS (
    SELECT id, 'dir' AS part,
           CASE WHEN multi_tenant THEN string_to_array(COALESCE(files_dir, ''), '/') ELSE ARRAY[]::text[] END AS segs
    FROM old_rows
    UNION ALL
    SELECT id, 'full',
           CASE WHEN multi_tenant THEN string_to_array(COALESCE(files_dir, ''), '/') ELSE ARRAY[]::text[] END
           || string_to_array(COALESCE(file_path, ''), '/')
    FROM old_rows
),
walk (id, part, segs, i, stack) AS (
    SELECT id, part, segs, 1, ARRAY[]::text[] FROM path_parts
    UNION ALL
    SELECT id, part, segs, i + 1,
           CASE
               WHEN segs[i] IN ('', '.') THEN stack
               WHEN segs[i] = '..' AND cardinality(stack) > 0 AND stack[cardinality(stack)] <> '..'
                   THEN stack[1:cardinality(stack) - 1]
               ELSE stack || segs[i]
           END
    FROM walk
    WHERE i <= cardinality(segs)
),
normalized AS (
    SELECT id, part, stack FROM walk WHERE i = cardinality(segs) + 1
),
predicted AS (
    SELECT o.*,
           CASE
               WHEN o.file_id IS NULL OR o.file_path IS NULL THEN NULL
               -- The task checks the file at the path as built, so the operating system resolves each '..':
               -- show that path as it is.
               WHEN o.file_path ~ '(^|/)\.\.(/|$)' THEN
                   CASE WHEN o.multi_tenant AND o.files_dir <> '' THEN o.files_dir || '/' ELSE '' END || o.file_path
               ELSE array_to_string(f.stack, '/')
           END AS disk_path,
           CASE
               WHEN o.found_configuration IS NULL THEN 'delete: configuration missing'
               WHEN o.customer_id IS NULL THEN 'delete: customer missing'
               WHEN o.file_id IS NULL THEN 'move'
               WHEN o.found_file IS NULL THEN 'delete: uploaded file row missing'
               WHEN o.multi_tenant AND o.files_dir IS NULL THEN 'stop: customer filesDir missing (task aborts)'
               WHEN o.file_path IS NULL THEN 'stop: filePath missing (task aborts)'
               -- A path with a '..' segment: the task checks containment on the path that the operating system
               -- resolves, and that path depends on which directories exist. The query cannot predict skip, move
               -- or delete for such a row.
               WHEN o.file_path ~ '(^|/)\.\.(/|$)' THEN 'check by hand: path has a .. segment'
               -- Contained: neither path starts with '..', and the whole path starts with the customer directory.
               WHEN d.stack[1] = '..' OR f.stack[1] = '..'
                    OR f.stack[1:cardinality(d.stack)] <> d.stack
                   THEN 'skip: path leaves files directory'
               WHEN o.remove THEN 'move'
               WHEN cardinality(f.stack) = cardinality(d.stack) THEN 'delete: path is the customer directory'
               ELSE 'check file on disk'
           END AS predicted_action
    FROM old_rows o
    JOIN normalized d ON d.id = o.id AND d.part = 'dir'
    JOIN normalized f ON f.id = o.id AND f.part = 'full'
)
SELECT id, configuration_id, customer_id, file_id, remove, multi_tenant, disk_path, predicted_action
FROM predicted
ORDER BY predicted_action, id;

-- The number of rows for each predicted action. The WITH clause is the same as above.
WITH RECURSIVE tenancy AS (
    SELECT EXISTS (SELECT 1 FROM customers WHERE id > 1) AS multi_tenant
),
old_rows AS (
    SELECT cf.id, cf.configurationId AS configuration_id, c.id AS found_configuration, cu.id AS customer_id,
           cf.fileId AS file_id, uf.id AS found_file, cf.remove, cf.filePath AS file_path,
           cu.filesDir AS files_dir, t.multi_tenant
    FROM configurationFiles cf
    CROSS JOIN tenancy t
    LEFT JOIN configurations c ON c.id = cf.configurationId
    LEFT JOIN customers cu ON cu.id = c.customerId
    LEFT JOIN uploadedFiles uf ON uf.id = cf.fileId
    WHERE cf.devicePath IS NOT NULL
),
-- The task reads <files.directory>/<customer directory>/<filePath>; the customer directory is filesDir in
-- multi-tenant mode, else empty. Normalize the customer directory and the whole path as
-- java.nio.file.Path.normalize() does: drop empty and '.' segments, and let '..' remove the segment before it.
path_parts AS (
    SELECT id, 'dir' AS part,
           CASE WHEN multi_tenant THEN string_to_array(COALESCE(files_dir, ''), '/') ELSE ARRAY[]::text[] END AS segs
    FROM old_rows
    UNION ALL
    SELECT id, 'full',
           CASE WHEN multi_tenant THEN string_to_array(COALESCE(files_dir, ''), '/') ELSE ARRAY[]::text[] END
           || string_to_array(COALESCE(file_path, ''), '/')
    FROM old_rows
),
walk (id, part, segs, i, stack) AS (
    SELECT id, part, segs, 1, ARRAY[]::text[] FROM path_parts
    UNION ALL
    SELECT id, part, segs, i + 1,
           CASE
               WHEN segs[i] IN ('', '.') THEN stack
               WHEN segs[i] = '..' AND cardinality(stack) > 0 AND stack[cardinality(stack)] <> '..'
                   THEN stack[1:cardinality(stack) - 1]
               ELSE stack || segs[i]
           END
    FROM walk
    WHERE i <= cardinality(segs)
),
normalized AS (
    SELECT id, part, stack FROM walk WHERE i = cardinality(segs) + 1
),
predicted AS (
    SELECT o.*,
           CASE
               WHEN o.file_id IS NULL OR o.file_path IS NULL THEN NULL
               -- The task checks the file at the path as built, so the operating system resolves each '..':
               -- show that path as it is.
               WHEN o.file_path ~ '(^|/)\.\.(/|$)' THEN
                   CASE WHEN o.multi_tenant AND o.files_dir <> '' THEN o.files_dir || '/' ELSE '' END || o.file_path
               ELSE array_to_string(f.stack, '/')
           END AS disk_path,
           CASE
               WHEN o.found_configuration IS NULL THEN 'delete: configuration missing'
               WHEN o.customer_id IS NULL THEN 'delete: customer missing'
               WHEN o.file_id IS NULL THEN 'move'
               WHEN o.found_file IS NULL THEN 'delete: uploaded file row missing'
               WHEN o.multi_tenant AND o.files_dir IS NULL THEN 'stop: customer filesDir missing (task aborts)'
               WHEN o.file_path IS NULL THEN 'stop: filePath missing (task aborts)'
               -- A path with a '..' segment: the task checks containment on the path that the operating system
               -- resolves, and that path depends on which directories exist. The query cannot predict skip, move
               -- or delete for such a row.
               WHEN o.file_path ~ '(^|/)\.\.(/|$)' THEN 'check by hand: path has a .. segment'
               -- Contained: neither path starts with '..', and the whole path starts with the customer directory.
               WHEN d.stack[1] = '..' OR f.stack[1] = '..'
                    OR f.stack[1:cardinality(d.stack)] <> d.stack
                   THEN 'skip: path leaves files directory'
               WHEN o.remove THEN 'move'
               WHEN cardinality(f.stack) = cardinality(d.stack) THEN 'delete: path is the customer directory'
               ELSE 'check file on disk'
           END AS predicted_action
    FROM old_rows o
    JOIN normalized d ON d.id = o.id AND d.part = 'dir'
    JOIN normalized f ON f.id = o.id AND f.part = 'full'
)
SELECT predicted_action, count(*) AS rows
FROM predicted
GROUP BY predicted_action
ORDER BY predicted_action;

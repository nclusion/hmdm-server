# Rename stored names that contain `;` or `%3B`

Use these rules for each row that [`path-parameter-url-check.sql`](path-parameter-url-check.sql) returns. Do the work before you deploy the release.

## 1. Find out if the row is server-local

A row is server-local in one of these two cases:

- `url_host` is empty. The value is a relative path, such as `uploadedFiles.filePath` or `/files/bg;1.png`.
- `url_host` is the host of this server's `base.url`. If the server has more than one host name, each one counts.

Every other row is an external URL on another host. The path-parameter filter does not see requests to other hosts, so an external URL with `;` still works. **Take no action on an external URL.** If you are not sure who serves a host, ask before you change the row.

## 2. Find the file on disk

`files.directory` holds every server-local file:

| Value | File on disk |
|---|---|
| `uploadedFiles.filePath`, `configurationFiles.filePath` | `<files.directory>/<customers.filesDir>/<value>` (the row's `customer_id` gives the customer) |
| A URL or a path that contains `/files/` | `<files.directory>/<the part after /files/, URL-decoded>` |

One file can have more than one row, for example an `uploadedFiles` row and the `configurationFiles` row that points to it. Rename the file once. Then change every row that names it.

## 3. Rename

**Before each rename, make sure that no file or folder with the target name exists.** If one exists, stop. Get a person to decide which file to keep. Do not overwrite it.

### A literal `;`

1. In the stored value, replace each `;` with `_`.
2. Rename the file (or the folder, if the `;` is in a folder name) on disk the same way.

Example: `cfg;file.txt` becomes `cfg_file.txt`, in the database and on disk.

### `%3B` (any case: `%3B` or `%3b`)

Do these steps on the last path segment. If `%3B` is in an earlier segment (a folder), do the same steps on that segment too.

1. URL-decode the segment. `app%3Bv2%20(1).apk` becomes `app;v2 (1).apk`.
2. Apply the rule of `FileUtil.adjustFileName`: replace space, `+`, `%` and `;` with `_`, and remove `(` and `)`. The result is `app_v2_1.apk`.
3. Put the result in the stored value in place of the old segment. In a URL column (`applicationVersions.url`, `urlArmeabi`, `urlArm64`, `configurationFiles.externalUrl`, `backgroundImageUrl`), URL-encode it first. A `filePath` column holds a plain path: store the name from step 2 as it is.
4. Rename the file on disk to the decoded and adjusted name from step 2 (`app_v2_1.apk`).

The order is important. Decode first, then adjust. `adjustFileName` replaces `%` before it replaces `;`. If you apply it to the encoded form, `%3B` becomes `_3B`, and the stored value no longer matches the file.

## 4. Check

Run `path-parameter-url-check.sql` again. It must return only external URLs.

The update cache in the root of `files.directory` (files from **Check for updates**) needs no rename. The server finds a file there under its adjusted name or under its raw name.

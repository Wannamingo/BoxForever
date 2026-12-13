# Artwork edition index

`XdbArtworkEditions.kt` is generated from `titles/*/*/info.json` in the same
pinned xemu-project/xdb revision used for cover URLs. It contains only the
edition ID to primary ID relationships, not artwork. No catalog scan or
extra metadata request runs on the phone.

The existing lookup (including the three regional overrides) runs first.
Only two HTTP 404 responses allow trying the indexed primary ID. A title ID
owned by multiple catalog entries is excluded; names are never matched.
Successful local covers retain their existing filenames. Negative markers
include a digest of the catalog revision and complete edition table, so
an updated index does not inherit obsolete misses.

To regenerate, check out xdb at the desired full commit SHA (a sparse
checkout of `/titles/*/*/info.json` suffices), then run from the project root:

```text
python tools/artwork/generate-xdb-editions.py --xdb PATH_TO_XDB --revision COMMIT_SHA
```

Review the generated diff. The generator verifies the checked-out revision,
rejects modified metadata and mismatched primary directories, and sorts its
output deterministically. Keep the existing manual overrides unless they
are independently reviewed; the generated table only supplies a fallback.

Metadata source: https://github.com/xemu-project/xdb

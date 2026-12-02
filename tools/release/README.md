# Release verification

Build from the intended tag and record the commit before compilation. Prepare
the release metadata with the canonical tag and download URLs, asset byte
size and SHA-256. Use the same metadata when preparing the GitHub release.

Run this check before pushing the tag or publishing the release:

```sh
python tools/release/verify.py X.Y.Z BoxForever-X.Y.Z-release.apk release.json \
  --built-from <recorded-source-commit> --aapt <sdk-build-tools>/aapt \
  --download-page README.md
```

The descriptor uses the GitHub release fields `tag_name`, `html_url`,
`prerelease` and `assets`, or their locally recorded equivalents `tag`
and `url`. The APK asset needs `name`, `browser_download_url`, `size`
and a `digest` of the form `sha256:<hex>`. Repeat `--download-page`
for each localized README or website page with a primary download link.
Verify the APK signature with Android's `apksigner` before this check.

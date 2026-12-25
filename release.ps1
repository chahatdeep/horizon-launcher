# Publishes a Horizon update: builds, uploads the APK to a GitHub release in chahatdeep/my-apps,
# then updates horizon/version.json there (which is what Horizon's updater checks).
# Before running: bump code= and name= (and write notes=) in version.properties.
# The release is created with --latest=false so MoreTube's release stays "Latest" on the repo page.
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$repo = 'chahatdeep/my-apps'
$clone = 'D:\my-apps'

# release builds never carry the updater's test hook (build.ps1 without -TestUpdates)
& "$here\android\build.ps1"
if (-not $?) { throw 'build failed' }
$ver = ConvertFrom-StringData (Get-Content -Raw "$here\version.properties")
$asset = "Horizon-$($ver.name).apk"
Copy-Item "$here\Horizon.apk" "$here\$asset" -Force
$tag = "horizon-v$($ver.name)"

if (-not (Test-Path $clone)) { gh repo clone $repo $clone; if ($LASTEXITCODE) { throw 'clone failed' } }
git -C $clone pull --ff-only
if ($LASTEXITCODE) { throw 'pull failed' }

# 1. the APK, as a release asset (it must exist before version.json points at it)
$notes = $ver.notes.Replace('\n', "`n")
gh release view $tag --repo $repo *> $null
if ($LASTEXITCODE) {
    gh release create $tag "$here\$asset" --repo $repo --title "Horizon $($ver.name)" --notes $notes --latest=false
} else {
    gh release upload $tag "$here\$asset" --repo $repo --clobber
    if ($LASTEXITCODE) { throw 'upload failed' }
    gh release edit $tag --repo $repo --draft=false --latest=false # an upload that failed earlier leaves a draft, which phones cannot download
}
if ($LASTEXITCODE) { throw 'release failed' }

# 2. the version file the app reads
New-Item -ItemType Directory -Force "$clone\horizon" | Out-Null
$json = [ordered]@{
    versionCode = [int]$ver.code
    versionName = $ver.name
    apk         = "https://github.com/$repo/releases/download/$tag/$asset"
    notes       = $notes
} | ConvertTo-Json
[IO.File]::WriteAllText("$clone\horizon\version.json", $json + "`n")
git -C $clone add horizon/version.json
git -C $clone commit -m "Horizon $($ver.name)"
if ($LASTEXITCODE) { throw 'commit failed' }
git -C $clone push
if ($LASTEXITCODE) { throw 'push failed' }
"Published Horizon $($ver.name) (code $($ver.code))"

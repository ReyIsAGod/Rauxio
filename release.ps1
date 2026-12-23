<#
.SYNOPSIS
  One-line Rauxio release: bump version, build, sign, tag, push, GitHub release.
.EXAMPLE
  $env:RAUXIO_KEYSTORE_PASSWORD = '<keystore password>'
  .\release.ps1                                        # auto-bump patch version
  .\release.ps1 -Version 1.0.4 -NotesFile notes.md     # explicit version + notes
.NOTES
  Requires: git, gh (authenticated), rauxio-release.jks next to this repo
  (default: <parent-of-repo>\rauxio-release.jks, override with -Keystore).
  Password is read only from $env:RAUXIO_KEYSTORE_PASSWORD, never stored.
#>
[CmdletBinding()]
param(
    [string]$Version,
    [string]$NotesFile,
    [string]$Keystore = (Join-Path (Split-Path -Parent $PSScriptRoot) 'rauxio-release.jks')
)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

function Assert-Ok($what) {
    if ($LASTEXITCODE -ne 0) { throw "$what failed (exit $LASTEXITCODE)" }
}
function Resolve-JavaHome {
    if ($env:JAVA_HOME -and (Test-Path "$env:JAVA_HOME\bin\java.exe")) { return $env:JAVA_HOME }
    $jdks = Join-Path $HOME '.gradle\jdks'
    if (Test-Path $jdks) {
        foreach ($d in (Get-ChildItem $jdks -Directory | Where-Object Name -Like 'jetbrains_s_r_o_-21*')) {
            if (Test-Path "$($d.FullName)\bin\java.exe") { return $d.FullName }
        }
    }
    if (Get-Command java -ErrorAction SilentlyContinue) { return $null }
    throw 'No JDK found: set JAVA_HOME to a JDK 21+ install.'
}
function Resolve-Sdk {
    $props = 'local.properties'
    $sdk = $null
    if (Test-Path $props) {
        $line = Select-String -Path $props -Pattern '^\s*sdk\.dir\s*=\s*(.+)' |
                Select-Object -First 1 -ExpandProperty Matches
        if ($line) { $sdk = $line.Groups[1].Value.Trim().Replace('\\', '\') }
    }
    if (-not $sdk) { $sdk = $env:ANDROID_HOME }
    if (-not $sdk -and (Test-Path "$env:LOCALAPPDATA\Android\Sdk")) { $sdk = "$env:LOCALAPPDATA\Android\Sdk" }
    if (-not $sdk) { throw 'Android SDK not found: set ANDROID_HOME or sdk.dir in local.properties.' }
    if (-not (Test-Path $props) -or -not (Select-String -Path $props -Pattern '^\s*sdk\.dir' -Quiet)) {
        "sdk.dir=$($sdk.Replace('\','\\'))" | Out-File -Encoding ascii -Append $props
    }
    return $sdk
}

# --- preflight -------------------------------------------------------------
if (-not $env:RAUXIO_KEYSTORE_PASSWORD) { throw 'Set $env:RAUXIO_KEYSTORE_PASSWORD first.' }
if (-not (Test-Path $Keystore)) { throw "Keystore not found: $Keystore" }
git diff --quiet;    if ($LASTEXITCODE -ne 0) { throw 'Uncommitted tracked changes - commit or stash first.' }
git diff --cached --quiet; if ($LASTEXITCODE -ne 0) { throw 'Staged changes present - commit first.' }

$env:JAVA_HOME = Resolve-JavaHome
$env:ANDROID_HOME = Resolve-Sdk
$bt = Get-ChildItem "$env:ANDROID_HOME\build-tools" -Directory |
      Where-Object { (Test-Path "$($_.FullName)\apksigner.bat") -and (Test-Path "$($_.FullName)\zipalign.exe") } |
      Sort-Object { [version]$_.Name } | Select-Object -Last 1 -ExpandProperty FullName
if (-not $bt) { throw 'build-tools with apksigner/zipalign not found under ANDROID_HOME.' }
# musikr's assembleTaglib shells out to `true`/`sh` (Unix) - put Git's usr\bin on PATH.
$gitUsrBin = Join-Path (Split-Path (Split-Path (Get-Command git).Source -Parent) -Parent) 'usr\bin'
if ((Test-Path "$gitUsrBin\true.exe") -and ($env:PATH -notlike "*$gitUsrBin*")) { $env:PATH = "$gitUsrBin;$env:PATH" }
$keytool = "$env:JAVA_HOME\bin\keytool.exe"
$alias = (& $keytool -list -keystore $Keystore -storepass $env:RAUXIO_KEYSTORE_PASSWORD |
          Where-Object { $_ -match 'PrivateKeyEntry' } |
          ForEach-Object { ($_ -split ',')[0].Trim() } | Select-Object -First 1)
if (-not $alias) { throw 'No PrivateKeyEntry alias in keystore (wrong password?).' }

# --- version ---------------------------------------------------------------
$gradle = 'app\build.gradle'
$content = Get-Content $gradle -Raw
$curName = [regex]::Match($content, 'versionName\s+"([^"]+)"').Groups[1].Value
$curCode = [int][regex]::Match($content, 'versionCode\s+(\d+)').Groups[1].Value
if (-not $Version) {
    $p = $curName.Split('.'); $p[-1] = [int]$p[-1] + 1; $Version = ($p -join '.')
}
$Version = $Version.TrimStart('v')
if ($Version -notmatch '^\d+\.\d+\.\d+$') { throw "Bad version: $Version" }
$tag = "v$Version"
if (git tag -l $tag) { throw "Tag $tag already exists." }
$prevTag = git tag -l --sort=-v:refname | Select-Object -First 1
$newCode = $curCode + 1
$content = $content -replace "(versionName\s+`"[^`"]+`")", "versionName `"$Version`""
$content = $content -replace "(versionCode\s+)\d+", "`${1}$newCode"
Set-Content $gradle -Value $content -NoNewline
Write-Host "Bumped $curName ($curCode) -> $Version ($newCode)"

# --- build + sign ------------------------------------------------------------
$initArgs = @()
if (Test-Path 'windows-debug.init.gradle') { $initArgs = @('-I', 'windows-debug.init.gradle') }
$ErrorActionPreference = 'Continue'  # Gradle/javac write notes to stderr; exit code is checked below
& .\gradlew.bat app:assembleRelease @initArgs
$ErrorActionPreference = 'Stop'
Assert-Ok 'Gradle release build'
$rel = 'app\build\outputs\apk\release'
$unsigned = "$rel\app-release-unsigned.apk"
$aligned  = "$rel\Rauxio-v$Version-aligned.apk"
$final    = "$rel\Rauxio-v$Version.apk"
& "$bt\zipalign.exe" -p -f 4 $unsigned $aligned
Assert-Ok 'zipalign'
& "$bt\apksigner.bat" sign --ks $Keystore --ks-key-alias $alias `
    --ks-pass 'env:RAUXIO_KEYSTORE_PASSWORD' --key-pass 'env:RAUXIO_KEYSTORE_PASSWORD' `
    --out $final $aligned
Assert-Ok 'apksigner sign'
$certOut = & "$bt\apksigner.bat" verify --print-certs $final
Assert-Ok 'apksigner verify'
$certOut | Select-Object -First 3
Remove-Item $aligned -ErrorAction SilentlyContinue

# --- git + GitHub release ------------------------------------------------------
$branch = git rev-parse --abbrev-ref HEAD
git add app/build.gradle
git commit -m "Rauxio v$Version"
Assert-Ok 'git commit'
git tag $tag
git push origin $branch
Assert-Ok 'git push branch'
git push origin $tag
Assert-Ok 'git push tag'

$notesPath = $NotesFile
if (-not $notesPath) {
    $notesPath = Join-Path $env:TEMP "rauxio-$Version-notes.md"
    $compare = if ($prevTag) { "`n`n**Full Changelog**: https://github.com/ReyIsAGod/Rauxio/compare/$prevTag...$tag`n" } else { '' }
    @"
## What's Changed
- TODO: describe this release

$compare
---
Android build: Rauxio-v$Version.apk attached (signed with the Rauxio release key; if you have a differently-signed Auxio installed, uninstall it first). Built on Windows, so this APK omits the FFmpeg decoder extension - FLAC/ALAC fall back to Android MediaCodec. A full FFmpeg build requires Linux/WSL.
"@ | Set-Content -Encoding utf8 $notesPath
    Write-Warning "No -NotesFile given; release notes stub written to $notesPath - edit before publishing next time."
}
gh release create $tag $final --title "Rauxio v$Version" --notes-file $notesPath
Assert-Ok 'gh release create'
Write-Host "Released $tag : https://github.com/ReyIsAGod/Rauxio/releases/tag/$tag"
